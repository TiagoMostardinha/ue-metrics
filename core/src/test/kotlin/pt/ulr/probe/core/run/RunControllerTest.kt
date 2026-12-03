package pt.ulr.probe.core.run

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pt.ulr.probe.core.Clock
import pt.ulr.probe.core.outcome.RadioCheck
import pt.ulr.probe.core.outcome.Service
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.schema.Direction
import pt.ulr.probe.core.schema.Outcome
import pt.ulr.probe.core.schema.Radio
import pt.ulr.probe.core.schema.Record
import pt.ulr.probe.core.schema.RecordCodec
import pt.ulr.probe.core.schema.RfSnapshot
import pt.ulr.probe.core.schema.RunResume
import pt.ulr.probe.core.schema.RunStart
import pt.ulr.probe.core.schema.RunStop
import pt.ulr.probe.core.schema.TestResult
import pt.ulr.probe.core.schema.TestSettings
import java.io.File

private val NR_OK = RadioReading(
    check = RadioCheck(Service.IN_SERVICE, "NR_SA", "00101", "10.45.0.7", wifiDefault = false),
    rf = RfSnapshot(1, -100.0, 8.0, 200),
    fields = RadioFields("NR_SA", "CONNECTED", "00101", 1, "0x66C000001", 650016, 78, -100.0, -11.0, 8.0, 200),
)
private val NO_SERVICE = RadioReading(
    check = RadioCheck(Service.OUT_OF_SERVICE, null, null, null, wifiDefault = false),
    rf = RfSnapshot(null, null, null, 4000),
    fields = RadioFields(null, "DISCONNECTED", null, null, null, null, null, null, null, null, 4000),
)

class FakeRadio(var reading: RadioReading = NR_OK) : RadioSource {
    var failure: Exception? = null
    override suspend fun read(): RadioReading {
        failure?.let { throw it }
        return reading
    }
}

class FakeGps : GpsSource {
    override fun latest() = GpsFix(41.1771, -8.5978, 4.0, 112.0, 1.3, 87.0, "gps", 300, -120)
}

class FakeCounters : MobileCounters {
    var tx = 0L
    var rx = 0L
    override fun txBytes() = tx
    override fun rxBytes() = rx
}

/** Replays fixture files; interval lines take one second of virtual time each. */
class FakeRunner(private val counters: FakeCounters, private val script: (call: Int, args: List<String>) -> String) : IperfRunner {
    val calls = mutableListOf<List<String>>()
    var hang = false

    override suspend fun run(args: List<String>, hardLimitMs: Long, silenceLimitMs: Long, onLine: (String) -> Unit): ExecResult {
        calls += args
        if (hang) {
            withTimeoutOrNull(hardLimitMs) { awaitCancellation() } // never returns before the limit
            return ExecResult(exitCode = null, timedOut = true)
        }
        val text = File(System.getProperty("repoRoot"), "fixtures/iperf/" + script(calls.size, args)).readText()
        val ul = "-R" !in args
        for (line in text.lineSequence()) {
            if ("\"event\": \"interval\"" in line) {
                delay(1000)
                val bytes = Regex("\"bytes\": (\\d+)").find(line)?.groupValues?.get(1)?.toLong() ?: 0
                if (ul) counters.tx += bytes else counters.rx += bytes
            }
            onLine(line)
        }
        return ExecResult(exitCode = 0)
    }
}

class OkPreflight : Preflight {
    var errors = emptyList<String>()
    var delayMs = 0L
    override suspend fun check(): List<String> {
        delay(delayMs)
        return errors
    }
}

class FakeDevice(var boot: String = "3f2a91c0") : DeviceInfoSource {
    override fun model() = "Pixel 7"
    override fun android() = "14"
    override fun app() = "0.1.0"
    override fun iperfVersion() = "3.20"
    override fun rooted() = true
    override fun bootId() = boot
}

@OptIn(ExperimentalCoroutinesApi::class)
class TestClock(private val scope: TestScope) : Clock {
    override fun wallMs() = 1_796_319_660_000 + scope.testScheduler.currentTime
    override fun monoMs() = scope.testScheduler.currentTime
}

/** US-004: run state machine and UL/DL test cycle, on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class RunControllerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val settings = TestSettings(server = "10.45.0.1")
    private val radio = FakeRadio()
    private val counters = FakeCounters()
    private val preflight = OkPreflight()
    private val device = FakeDevice()

    private fun okRunner() = FakeRunner(counters) { _, args -> if ("-R" in args) "dl_ok.jsonl" else "ul_ok.jsonl" }

    private fun TestScope.controller(runner: IperfRunner, scope: CoroutineScope = this) =
        RunController(scope, TestClock(this), tmp.root, { "ue01" }, { NetworkPolicy("00101") }, radio, FakeGps(), counters, runner, preflight, device)

    private fun records(): List<Record> {
        val dir = tmp.root.listFiles()!!.single()
        return File(dir, "phone.jsonl").readLines().map { RecordCodec.decode(it) }
    }

    @Test
    fun `failed preflight stays idle, shows the errors and creates no run file`() = runTest {
        preflight.errors = listOf("Wi-Fi is connected")
        val c = controller(okRunner())
        c.start(settings, null)
        c.join()
        assertEquals(RunState.IDLE, c.live.value.state)
        assertEquals(listOf("Wi-Fi is connected"), c.live.value.preflightErrors)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `a run alternates UL and DL, writes one test row per slot and closes with run_stop`() = runTest {
        val runner = okRunner()
        val c = controller(runner)
        assertTrue(c.start(settings, "cfgA"))
        advanceTimeBy(60_000)
        assertEquals(RunState.RUNNING, c.live.value.state)
        c.stop()
        c.join()
        assertEquals(RunState.IDLE, c.live.value.state)

        val recs = records()
        assertTrue(recs.first() is RunStart)
        assertTrue(recs.last() is RunStop)
        assertEquals((1L..recs.size).toList(), recs.map { it.seq })
        val tests = recs.filterIsInstance<TestResult>()
        assertEquals(runner.calls.size, tests.size)
        assertTrue(tests.size >= 8)
        tests.forEachIndexed { i, t -> assertEquals(if (i % 2 == 0) Direction.UL else Direction.DL, t.dir) }
        assertTrue(tests.all { it.outcome == Outcome.OK })
        assertEquals(2290000.0, tests.first().serverBps!!, 0.0)
        assertEquals(tests.size, (recs.last() as RunStop).counts["tests"])
        assertTrue(runner.calls.first().containsAll(listOf("-B", "10.45.0.7", "-p", "5202")))
    }

    @Test
    fun `the run file passes the pull script's checker`() = runTest {
        val python = listOf("python3", "--version").let { runCatching { ProcessBuilder(it).start().waitFor() }.getOrNull() }
        org.junit.Assume.assumeTrue("python3 not available", python == 0)
        val c = controller(okRunner())
        c.start(settings, "cfgA")
        advanceTimeBy(30_000)
        c.stop()
        c.join()
        val script = File(System.getProperty("repoRoot"), "scripts/check_runs.py")
        val p = ProcessBuilder("python3", script.path, tmp.root.path).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(out, 0, p.waitFor())
        assertTrue(out, out.startsWith("OK"))
    }

    @Test
    fun `radio is sampled every second, including while a test runs`() = runTest {
        val c = controller(okRunner())
        c.start(settings, null)
        advanceTimeBy(30_000)
        c.stop()
        c.join()
        val radioMono = records().filterIsInstance<Radio>().map { it.monoMs }
        assertTrue(radioMono.size >= 29)
        assertTrue(radioMono.zipWithNext().all { (a, b) -> b - a <= 2_000 })
    }

    @Test
    fun `no service skips iperf and records COV_NO_SERVICE`() = runTest {
        radio.reading = NO_SERVICE
        val runner = okRunner()
        val c = controller(runner)
        c.start(settings, null)
        advanceTimeBy(5_000)
        assertEquals("5G lost (no service)", c.live.value.alert)
        c.stop()
        c.join()
        assertTrue(runner.calls.isEmpty())
        val tests = records().filterIsInstance<TestResult>()
        assertTrue(tests.isNotEmpty())
        assertTrue(tests.all { it.outcome == Outcome.COV_NO_SERVICE && it.bps == null })
    }

    @Test
    fun `a hung iperf3 is killed at the hard limit and sampling never stops`() = runTest {
        val runner = okRunner().apply { hang = true }
        val c = controller(runner)
        c.start(settings, null)
        advanceTimeBy(25_000)
        c.stop()
        c.join()
        val recs = records()
        val tests = recs.filterIsInstance<TestResult>()
        assertTrue(tests.isNotEmpty())
        assertTrue(tests.all { it.outcome == Outcome.TEST_TIMEOUT })
        val radioMono = recs.filterIsInstance<Radio>().map { it.monoMs }
        assertTrue(radioMono.zipWithNext().all { (a, b) -> b - a <= 2_000 })
    }

    @Test
    fun `server busy is retried up to three times`() = runTest {
        val runner = FakeRunner(counters) { call, args ->
            when {
                call <= 2 -> "server_busy.jsonl"
                "-R" in args -> "dl_ok.jsonl"
                else -> "ul_ok.jsonl"
            }
        }
        val c = controller(runner)
        c.start(settings, null)
        advanceTimeBy(9_000)
        c.stop()
        c.join()
        val first = records().filterIsInstance<TestResult>().first()
        assertEquals(Outcome.OK, first.outcome)
        assertTrue(runner.calls.size >= 3)
    }

    @Test
    fun `an interrupted run resumes with run_resume and keeps a gap-free seq`() = runTest {
        val killable = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val first = controller(okRunner(), killable)
        first.start(settings, "cfgA")
        advanceTimeBy(12_000)
        killable.cancel() // the app is killed: no run_stop

        assertTrue(RunController.findInterrupted(tmp.root) != null)
        device.boot = "9b01aa7e"
        val second = controller(okRunner())
        assertTrue(second.resumeInterrupted())
        advanceTimeBy(12_000)
        second.stop()
        second.join()

        val recs = records()
        assertEquals((1L..recs.size).toList(), recs.map { it.seq })
        val resume = recs.filterIsInstance<RunResume>().single()
        assertEquals("3f2a91c0", resume.prevBootId)
        assertEquals("reboot", resume.reason)
        assertTrue(recs.last() is RunStop)
        val ids = recs.filterIsInstance<TestResult>().map { it.testId }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids.size, (recs.last() as RunStop).counts["tests"])
        assertFalse(RunController.findInterrupted(tmp.root) != null)
    }

    @Test
    fun `stop during preflight cancels the start without creating a run`() = runTest {
        preflight.delayMs = 5_000
        val runner = okRunner()
        val c = controller(runner)
        c.start(settings, null)
        advanceTimeBy(1_000)
        assertEquals(RunState.PREFLIGHT, c.live.value.state)
        c.stop()
        c.join()
        assertEquals(RunState.IDLE, c.live.value.state)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
        assertTrue(runner.calls.isEmpty())
    }

    @Test
    fun `a platform error reading the radio is recorded as unknown and the run goes on`() = runTest {
        radio.failure = SecurityException("READ_PHONE_STATE revoked")
        val c = controller(okRunner())
        c.start(settings, null)
        advanceTimeBy(10_000)
        assertEquals(RunState.RUNNING, c.live.value.state)
        c.stop()
        c.join()
        val recs = records()
        assertTrue(recs.filterIsInstance<Radio>().all { it.rat == null && it.ageMs == null })
        assertTrue(recs.last() is RunStop)
    }

    @Test
    fun `an unexpected error ends the run cleanly and a new run can start`() = runTest {
        val broken = object : IperfRunner {
            override suspend fun run(args: List<String>, hardLimitMs: Long, silenceLimitMs: Long, onLine: (String) -> Unit): ExecResult =
                throw IllegalStateException("runner bug")
        }
        val c = controller(broken)
        c.start(settings, null)
        c.join()
        assertEquals(RunState.IDLE, c.live.value.state)
        assertTrue(c.live.value.error!!.contains("runner bug"))
        val stop = records().last() as RunStop
        assertEquals("error", stop.reason)
        assertTrue(c.start(settings, null))
        c.stop()
        c.join()
    }

    @Test
    fun `an interrupted run that is not resumed is closed with reason interrupted`() = runTest {
        val killable = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        controller(okRunner(), killable).apply { start(settings, null) }
        advanceTimeBy(12_000)
        killable.cancel()

        val c = controller(okRunner())
        val closed = c.closeInterrupted()
        assertTrue(closed != null)
        val recs = records()
        val stop = recs.last() as RunStop
        assertEquals("interrupted", stop.reason)
        assertEquals(recs.filterIsInstance<TestResult>().size, stop.counts["tests"])
        assertEquals((1L..recs.size).toList(), recs.map { it.seq })
        assertEquals(null, c.closeInterrupted())
    }

    @Test
    fun `a second start while running is refused`() = runTest {
        val c = controller(okRunner())
        assertTrue(c.start(settings, null))
        advanceTimeBy(1_000)
        assertFalse(c.start(settings, null))
        c.stop()
        c.join()
    }
}

class IperfArgsTest {
    private val s = TestSettings(server = "10.45.0.1")

    @Test
    fun `UL test sends to 5202, binds the cell IP and asks for the server's report`() {
        val a = IperfArgs.build(s, Direction.UL, "10.45.0.7", "r/ul/1")
        assertEquals(listOf("-c", "10.45.0.1", "-p", "5202", "-4", "-B", "10.45.0.7", "-t", "4", "-O", "1"), a.take(11))
        assertTrue(a.containsAll(listOf("--json-stream", "--get-server-output", "--snd-timeout", "--extra-data", "r/ul/1")))
        assertFalse("-R" in a)
    }

    @Test
    fun `DL test is reverse mode on 5201 with a receive timeout`() {
        val a = IperfArgs.build(s, Direction.DL, "10.45.0.7", "r/dl/2")
        assertTrue(a.containsAll(listOf("-R", "-p", "5201", "-t", "3", "--rcv-timeout", "4000")))
        assertFalse("--get-server-output" in a)
    }

    @Test
    fun `the hard limit covers test time, omit and 5 s`() {
        assertEquals(10_000L, IperfArgs.hardLimitMs(s, Direction.UL))
        assertEquals(9_000L, IperfArgs.hardLimitMs(s, Direction.DL))
    }
}
