package pt.ulr.probe.core.run

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pt.ulr.probe.core.Clock
import pt.ulr.probe.core.iperf.IperfRun
import pt.ulr.probe.core.iperf.IperfStreamParser
import pt.ulr.probe.core.iperf.StreamEvent
import pt.ulr.probe.core.iperf.summarize
import pt.ulr.probe.core.isoUtc
import pt.ulr.probe.core.journal.RunJournal
import pt.ulr.probe.core.outcome.Decision
import pt.ulr.probe.core.outcome.ExecInfo
import pt.ulr.probe.core.outcome.OutcomeMapper
import pt.ulr.probe.core.outcome.RadioCheck
import pt.ulr.probe.core.outcome.Service
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.radio.EventDetector
import pt.ulr.probe.core.schema.DeviceInfo
import pt.ulr.probe.core.schema.Direction
import pt.ulr.probe.core.schema.Event
import pt.ulr.probe.core.schema.Flags
import pt.ulr.probe.core.schema.Gps
import pt.ulr.probe.core.schema.Interval
import pt.ulr.probe.core.schema.Outcome
import pt.ulr.probe.core.schema.PathSnapshot
import pt.ulr.probe.core.schema.RecordCodec
import pt.ulr.probe.core.schema.RfSnapshot
import pt.ulr.probe.core.schema.RunResume
import pt.ulr.probe.core.schema.RunStart
import pt.ulr.probe.core.schema.RunStop
import pt.ulr.probe.core.schema.TestPath
import pt.ulr.probe.core.schema.TestResult
import pt.ulr.probe.core.schema.TestSettings
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

enum class RunState { IDLE, PREFLIGHT, RUNNING, STOPPING }

data class LastTest(val dir: Direction, val bps: Double?, val peakBps: Double?, val outcome: Outcome, val monoMs: Long)

/** Everything the live screen shows. Updated by the controller; the UI only reads it. */
data class LiveState(
    val state: RunState = RunState.IDLE,
    val runId: String? = null,
    val label: String? = null,
    val preflightErrors: List<String> = emptyList(),
    val lastSeq: Long = 0,
    val fileBytes: Long = 0,
    val filePath: String? = null,
    val radio: RadioFields? = null,
    val gps: GpsFix? = null,
    val currentDir: Direction? = null,
    val currentBps: Double? = null,
    val lastUl: LastTest? = null,
    val lastDl: LastTest? = null,
    val counts: Map<Outcome, Int> = emptyMap(),
    /** Set while 5G is lost or values are stale; cleared when things recover. */
    val alert: String? = null,
    /** Error that stopped or prevented the run (e.g. storage), shown until the next start. */
    val error: String? = null,
)

/** Thresholds for the stale flags (design: radio > 2 s, GPS > 5 s or > 25 m). */
object Staleness {
    const val RADIO_MS = 2_000L
    const val GPS_MS = 5_000L
    const val GPS_ACC_M = 25.0
}

/**
 * Runs one measurement walk: IDLE → PREFLIGHT → RUNNING → STOPPING → IDLE.
 *
 * While running, two loops share the journal: a 1 Hz sampler that writes `radio` and `gps`
 * records and never pauses, and the test loop that alternates UL and DL iperf3 tests and writes
 * exactly one `test` record per slot. Start and stop only come from the UI.
 */
class RunController(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val runsDir: File,
    /** Device id and network policy are read when used, so settings changes apply without a restart. */
    private val dev: () -> String,
    private val policy: () -> NetworkPolicy,
    private val radio: RadioSource,
    private val gps: GpsSource,
    private val counters: MobileCounters,
    private val runner: IperfRunner,
    private val preflight: Preflight,
    private val device: DeviceInfoSource,
    private val skip: SkipPolicy = NoSkip,
) {
    private val _live = MutableStateFlow(LiveState())
    val live: StateFlow<LiveState> = _live.asStateFlow()

    private val stopRequested = MutableStateFlow(false)
    private var job: Job? = null

    /** Starts a new run unless one is already active. */
    fun start(settings: TestSettings, label: String?): Boolean {
        if (_live.value.state != RunState.IDLE) return false
        stopRequested.value = false
        _live.value = LiveState(state = RunState.PREFLIGHT, label = label)
        job = scope.launch {
            val errors = preflight.check()
            if (errors.isNotEmpty() || stopRequested.value) {
                _live.update { it.copy(state = RunState.IDLE, preflightErrors = errors) }
                return@launch
            }
            val runId = newRunId()
            val pre = readRadio()
            val journal = try {
                RunJournal(runsDir, dev(), runId, device.bootId(), clock).also { j ->
                    j.append {
                        RunStart(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                            bootId = it.bootId, label = label, settings = settings,
                            device = DeviceInfo(device.model(), device.android(), device.app(),
                                device.iperfVersion(), device.rooted()),
                            path = PathSnapshot(if (pre.check.wifiDefault == true) "on" else "off", pre.check.rat,
                                pre.check.plmn, pre.check.cellIp))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _live.update { it.copy(state = RunState.IDLE, error = "cannot open run file: ${e.message}") }
                return@launch
            }
            runLoops(journal, settings, label, firstTestN = 1, initialCounts = emptyMap())
        }
        return true
    }

    /**
     * Continues a run that was interrupted (app killed, phone rebooted): writes `run_resume`
     * and carries on with the settings from its `run_start`. Returns false if nothing to resume.
     */
    fun resumeInterrupted(): Boolean {
        if (_live.value.state != RunState.IDLE) return false
        val (runId, start) = findInterrupted(runsDir) ?: return false
        stopRequested.value = false
        _live.value = LiveState(state = RunState.RUNNING, runId = runId, label = start.label)
        job = scope.launch {
            val journal = try {
                RunJournal(runsDir, dev(), runId, device.bootId(), clock).also { j ->
                    val rec = j.recovery
                    j.append {
                        RunResume(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                            bootId = it.bootId, prevBootId = rec.lastBootId, lastSeqBefore = rec.lastSeq,
                            reason = if (rec.lastBootId == device.bootId()) "process_restart" else "reboot")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _live.update { it.copy(state = RunState.IDLE, error = "cannot resume $runId: ${e.message}") }
                return@launch
            }
            // Test numbers only need to be unique within the run; seq is always larger than any earlier n.
            runLoops(journal, start.settings, start.label, firstTestN = journal.lastSeq,
                initialCounts = journal.recovery.outcomeCounts)
        }
        return true
    }

    /**
     * Closes a run that was cut off (e.g. the app was updated or force-stopped) and is not going to
     * be resumed: appends `run_stop` with reason `interrupted` so the file is complete. Only while idle.
     * Returns the run id that was closed, or null.
     */
    fun closeInterrupted(): String? {
        if (_live.value.state != RunState.IDLE) return null
        val (runId, _) = findInterrupted(runsDir) ?: return null
        return runCatching {
            RunJournal(runsDir, dev(), runId, device.bootId(), clock).use { j ->
                val counts = j.recovery.outcomeCounts
                j.append {
                    RunStop(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                        bootId = it.bootId, reason = "interrupted", finalSeq = it.seq,
                        counts = counts.mapKeys { (k, _) -> k.name } + ("tests" to counts.values.sum()))
                }
            }
            runId
        }.getOrNull()
    }

    /** Asks the run to stop after the current test, or cancels a start that is still in preflight. */
    fun stop() {
        when (_live.value.state) {
            RunState.PREFLIGHT -> stopRequested.value = true
            RunState.RUNNING -> {
                stopRequested.value = true
                _live.update { it.copy(state = RunState.STOPPING) }
            }
            else -> Unit
        }
    }

    suspend fun join() {
        job?.join()
    }

    private suspend fun runLoops(
        journal: RunJournal,
        settings: TestSettings,
        label: String?,
        firstTestN: Long,
        initialCounts: Map<Outcome, Int>,
    ) {
        val counts = initialCounts.toMutableMap()
        _live.update {
            it.copy(state = if (stopRequested.value) RunState.STOPPING else RunState.RUNNING, runId = journal.runId,
                label = label, filePath = journal.file.absolutePath, error = null, preflightErrors = emptyList())
        }
        var failure: String? = null
        try {
            coroutineScope {
                val sampler = launch { sampleLoop(journal) }
                try {
                    testLoop(journal, settings, counts, firstTestN)
                } finally {
                    sampler.cancelAndJoin()
                }
            }
        } catch (e: CancellationException) {
            throw e // the app is being killed: leave the run open so it can be resumed
        } catch (e: Exception) {
            failure = "run stopped by an error: ${e::class.simpleName}: ${e.message}"
        }
        try {
            journal.append {
                RunStop(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                    bootId = it.bootId, reason = if (failure != null) "error" else "ui", finalSeq = it.seq,
                    counts = counts.mapKeys { (k, _) -> k.name } + ("tests" to counts.values.sum()))
            }
        } catch (e: Exception) {
            failure = failure ?: "could not write run_stop: ${e.message}"
        }
        runCatching { journal.close() }
        _live.update {
            it.copy(state = RunState.IDLE, lastSeq = journal.lastSeq, fileBytes = journal.sizeBytes,
                currentDir = null, currentBps = null, error = failure)
        }
    }

    private suspend fun sampleLoop(journal: RunJournal) {
        val events = EventDetector()
        while (true) { // ends when the run cancels the sampler
            val t0 = clock.monoMs()
            val reading = readRadio()
            journal.append { reading.fields.toRecord(it.dev, it.runId, it.seq, it.ts, it.monoMs, it.bootId) }
            val fix = latestGps()
            for (e in events.onSample(reading, fix)) {
                journal.append {
                    Event(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                        bootId = it.bootId, kind = e.kind, detail = e.detail)
                }
            }
            if (fix != null) {
                journal.append {
                    Gps(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                        bootId = it.bootId, lat = fix.lat, lon = fix.lon, accM = fix.accM, altM = fix.altM,
                        spdMps = fix.spdMps, brgDeg = fix.brgDeg, provider = fix.provider, ageMs = fix.ageMs,
                        gpsTimeOffsetMs = fix.gpsTimeOffsetMs, satsUsed = fix.satsUsed, satsVisible = fix.satsVisible)
                }
            }
            _live.update {
                it.copy(radio = reading.fields, gps = fix, lastSeq = journal.lastSeq, fileBytes = journal.sizeBytes,
                    alert = alertFor(reading, fix, it))
            }
            delay((SAMPLE_PERIOD_MS - (clock.monoMs() - t0)).coerceAtLeast(0))
        }
    }

    private suspend fun testLoop(journal: RunJournal, s: TestSettings, counts: MutableMap<Outcome, Int>, firstTestN: Long) {
        var n = firstTestN
        while (!stopRequested.value) {
            for (dir in listOf(Direction.UL, Direction.DL)) {
                if (stopRequested.value) return
                val result = slot(journal, s, dir, n++)
                counts.merge(result.outcome, 1, Int::plus)
                val last = LastTest(dir, result.serverBps ?: result.bps, result.peakBps, result.outcome, result.monoMs)
                _live.update {
                    it.copy(counts = counts.toMap(), currentDir = null, currentBps = null,
                        lastUl = if (dir == Direction.UL) last else it.lastUl,
                        lastDl = if (dir == Direction.DL) last else it.lastDl,
                        lastSeq = journal.lastSeq, fileBytes = journal.sizeBytes)
                }
                // The gap doubles as the stop check, so Stop never waits for a full gap.
                withTimeoutOrNull(s.gapMs) { stopRequested.first { it } }
            }
        }
    }

    private suspend fun slot(journal: RunJournal, s: TestSettings, dir: Direction, n: Long): TestResult {
        val testId = "${journal.runId}/${dir.name.lowercase()}/$n"
        val wallStart = clock.wallMs()
        val monoStart = clock.monoMs()
        val pre = readRadio()
        val gpsStart = latestGps()
        val skipReason = skip.skipReason()
        val port = if (dir == Direction.UL) s.ulPort else s.dlPort
        val target = if (dir == Direction.UL) s.ulS else s.dlS

        OutcomeMapper.beforeTest(skipReason, pre.check, policy())?.let { d ->
            return writeTest(journal, testId, dir, port, wallStart, monoStart, target, d, pre, null, gpsStart,
                run = null, exec = null, mobileTx = null, mobileRx = null)
        }

        _live.update { it.copy(currentDir = dir, currentBps = null) }
        val args = IperfArgs.build(s, dir, pre.check.cellIp, testId)
        var attempt = 0
        while (true) {
            val tx0 = runCatching { counters.txBytes() }.getOrNull()
            val rx0 = runCatching { counters.rxBytes() }.getOrNull()
            val parser = IperfStreamParser()
            val exec = runner.run(args, IperfArgs.hardLimitMs(s, dir), SILENCE_LIMIT_MS) { line ->
                val ev = parser.feed(line)
                if (ev is StreamEvent.Interval) {
                    val iv = ev.sample
                    journal.append {
                        Interval(dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs,
                            bootId = it.bootId, testId = testId, dir = dir, i = iv.index, startS = iv.startS,
                            endS = iv.endS, omitted = iv.omitted, bytes = iv.bytes, bps = iv.bps, retx = iv.retx,
                            cwnd = iv.cwnd, rttMs = iv.rttMs)
                    }
                    if (!iv.omitted) _live.update { it.copy(currentBps = iv.bps, lastSeq = journal.lastSeq) }
                }
            }
            val run = parser.result()
            val busy = !run.started && run.error?.contains("busy", ignoreCase = true) == true
            if (busy && attempt < BUSY_RETRIES && !stopRequested.value) {
                attempt++
                delay(BUSY_RETRY_DELAY_MS)
                continue
            }
            val tx1 = runCatching { counters.txBytes() }.getOrNull()
            val rx1 = runCatching { counters.rxBytes() }.getOrNull()
            val post = readRadio()
            val mobileTx = if (tx0 != null && tx1 != null) tx1 - tx0 else null
            val mobileRx = if (rx0 != null && rx1 != null) rx1 - rx0 else null
            val decision = OutcomeMapper.afterTest(
                pre.check, post.check, policy(),
                ExecInfo(exec.execError, exec.timedOut, exec.exitCode),
                run, run.summarize(), target,
                if (dir == Direction.UL) mobileTx else mobileRx,
            )
            return writeTest(journal, testId, dir, port, wallStart, monoStart, target, decision, pre, post, gpsStart,
                run, exec, mobileTx, mobileRx)
        }
    }

    private fun writeTest(
        journal: RunJournal,
        testId: String,
        dir: Direction,
        port: Int,
        wallStart: Long,
        monoStart: Long,
        target: Int,
        d: Decision,
        pre: RadioReading,
        post: RadioReading?,
        gpsStart: GpsFix?,
        run: IperfRun?,
        exec: ExecResult?,
        mobileTx: Long?,
        mobileRx: Long?,
    ): TestResult {
        val summary = run?.summarize()
        val wallEnd = clock.wallMs()
        val monoEnd = clock.monoMs()
        val flags = Flags(
            rlfRecovered = false,
            radioStale = stale(pre) || (post != null && stale(post)),
            gpsStale = gpsStart == null || (gpsStart.ageMs ?: Long.MAX_VALUE) > Staleness.GPS_MS ||
                (gpsStart.accM ?: Double.MAX_VALUE) > Staleness.GPS_ACC_M,
            cellChange = post != null && pre.rf.pci != null && post.rf.pci != null && pre.rf.pci != post.rf.pci,
            clockJump = abs((wallEnd - wallStart) - (monoEnd - monoStart)) > 1_000,
            thermal = skip.thermalThrottling(),
        )
        return journal.append {
            TestResult(
                dev = it.dev, runId = it.runId, seq = it.seq, ts = it.ts, monoMs = it.monoMs, bootId = it.bootId,
                testId = testId, dir = dir, port = port, tStart = isoUtc(wallStart), monoStartMs = monoStart,
                durS = summary?.durS ?: 0.0, targetS = target, nIv = summary?.nIv ?: 0,
                bps = summary?.bps, peakBps = summary?.peakBps, serverBps = run?.serverBps,
                bytes = summary?.bytes, retx = summary?.retx, rttMeanMs = summary?.rttMeanMs, stallS = summary?.stallS,
                outcome = d.outcome, outcomeDetail = d.detail, pathDetail = d.pathDetail, skipReason = d.skipReason,
                errorDetail = d.errorDetail, exit = exec?.exitCode, flags = flags,
                rfStart = pre.rf, rfEnd = post?.rf, gpsStart = gpsStart?.snapshot(),
                path = if (run != null) TestPath(pre.check.cellIp, mobileTx, mobileRx, pre.check.rat) else null,
            )
        } as TestResult
    }

    /** A radio reading that never throws: timeouts and platform errors become an unknown reading. */
    private suspend fun readRadio(): RadioReading = try {
        withTimeoutOrNull(RADIO_TIMEOUT_MS) { radio.read() } ?: UNKNOWN_READING
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        UNKNOWN_READING
    }

    private fun latestGps(): GpsFix? = runCatching { gps.latest() }.getOrNull()

    private fun stale(r: RadioReading) = (r.rf.ageMs ?: Long.MAX_VALUE) > Staleness.RADIO_MS

    private fun alertFor(r: RadioReading, fix: GpsFix?, s: LiveState): String? = when {
        r.check.positivelyNoService -> "5G lost (no service)"
        policy().requireNr && r.check.isNr == false -> "Not on 5G (${r.check.rat})"
        r.check.wifiDefault == true -> "Wi-Fi is on — tests are not valid"
        s.lastUl?.outcome == Outcome.COV_DROP || s.lastDl?.outcome == Outcome.COV_DROP -> "5G dropped during the last test"
        stale(r) -> "Radio values are stale"
        fix == null || (fix.ageMs ?: Long.MAX_VALUE) > Staleness.GPS_MS -> "GPS fix is stale"
        else -> null
    }

    private fun newRunId(): String = "${dev()}-" + RUN_ID_TIME.format(Instant.ofEpochMilli(clock.wallMs()))

    companion object {
        const val SAMPLE_PERIOD_MS = 1_000L
        const val RADIO_TIMEOUT_MS = 1_500L
        const val SILENCE_LIMIT_MS = 3_000L
        const val BUSY_RETRIES = 3
        const val BUSY_RETRY_DELAY_MS = 1_000L

        private val RUN_ID_TIME: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        private val UNKNOWN_READING = RadioReading(
            check = RadioCheck(Service.UNKNOWN, null, null, null, null),
            rf = RfSnapshot(null, null, null, null),
            fields = RadioFields(null, null, null, null, null, null, null, null, null, null, null),
        )

        /** Finds a run with a `run_start` but no `run_stop`, returning its id and start record. */
        fun findInterrupted(runsDir: File): Pair<String, RunStart>? {
            val dirs = runsDir.listFiles { f -> f.isDirectory }?.sortedByDescending { it.name } ?: return null
            for (d in dirs) {
                val f = File(d, "phone.jsonl")
                if (!f.exists()) continue
                var start: RunStart? = null
                var stopped = false
                f.useLines { lines ->
                    lines.forEach { line ->
                        val r = runCatching { RecordCodec.decode(line) }.getOrNull()
                        if (r is RunStart) start = r
                        if (r is RunStop) stopped = true
                    }
                }
                val s = start
                if (s != null && !stopped) return d.name to s
            }
            return null
        }
    }
}
