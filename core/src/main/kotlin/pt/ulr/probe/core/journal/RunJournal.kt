package pt.ulr.probe.core.journal

import pt.ulr.probe.core.Clock
import pt.ulr.probe.core.isoUtc
import pt.ulr.probe.core.schema.Event
import pt.ulr.probe.core.schema.InvalidRecordException
import pt.ulr.probe.core.schema.Outcome
import pt.ulr.probe.core.schema.Record
import pt.ulr.probe.core.schema.RecordCodec
import pt.ulr.probe.core.schema.RunResume
import pt.ulr.probe.core.schema.RunStart
import pt.ulr.probe.core.schema.RunStop
import pt.ulr.probe.core.schema.TestResult
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** Envelope values handed to a record builder; the journal owns `seq`, `ts` and `mono_ms`. */
data class Envelope(
    val dev: String,
    val runId: String,
    val seq: Long,
    val ts: String,
    val monoMs: Long,
    val bootId: String,
)

/** What was found in an existing run file when it was reopened. */
data class Recovery(
    val lastSeq: Long,
    val hasRunStart: Boolean,
    val hasRunStop: Boolean,
    /** `boot_id` of the last valid record, to fill `run_resume.prev_boot_id`. */
    val lastBootId: String?,
    /** Bytes of a cut-off last line that were moved to `phone.jsonl.corrupt`. */
    val corruptBytes: Int,
    /** Outcomes of the `test` records already in the file, so `run_stop` can count the whole run. */
    val outcomeCounts: Map<Outcome, Int> = emptyMap(),
) {
    /** The run was interrupted (app killed or phone rebooted) and should continue with a `run_resume`. */
    val needsResume: Boolean get() = hasRunStart && !hasRunStop
}

/**
 * Append-only JSONL journal for one run: `<runsDir>/<runId>/phone.jsonl`.
 *
 * A single writer assigns `seq` 1..N with no gaps; nothing is shown or published that is not
 * written here first. Records that matter (`test`, `event`, `run_*`) are fsynced immediately;
 * the 1 Hz radio/GPS/interval records are fsynced at most every [syncIntervalMs], so a crash
 * loses at most that much of them and never a test result.
 */
class RunJournal(
    runsDir: File,
    val dev: String,
    val runId: String,
    private val bootId: String,
    private val clock: Clock,
    private val syncIntervalMs: Long = 5_000,
) : AutoCloseable {
    val dir = File(runsDir, runId)
    val file = File(dir, "phone.jsonl")
    val recovery: Recovery
    private val out: FileOutputStream
    private var nextSeq: Long
    private var lastSyncMono: Long
    private var closed = false

    /** Number of fsyncs performed; exposed for tests and the live UI. */
    var syncCount = 0
        private set

    init {
        dir.mkdirs()
        recovery = recover()
        nextSeq = recovery.lastSeq + 1
        out = FileOutputStream(file, true)
        lastSyncMono = clock.monoMs()
    }

    val lastSeq: Long @Synchronized get() = nextSeq - 1

    /** Size of the run file in bytes. */
    val sizeBytes: Long get() = file.length()

    /**
     * Assigns the next `seq`, builds the record with [build], validates it and appends it.
     * Returns the record as written.
     */
    @Synchronized
    fun append(build: (Envelope) -> Record): Record {
        check(!closed) { "journal for $runId is closed" }
        val env = Envelope(dev, runId, nextSeq, isoUtc(clock.wallMs()), clock.monoMs(), bootId)
        val record = build(env)
        require(record.seq == env.seq && record.runId == runId && record.dev == dev) {
            "record must use the envelope it was given"
        }
        RecordCodec.validate(record)
        val line = (RecordCodec.encode(record) + "\n").toByteArray(Charsets.UTF_8)
        val sizeBefore = out.channel.size()
        try {
            out.write(line)
        } catch (e: IOException) {
            // Drop any partial line so the next record starts on a clean line and reuses this seq.
            runCatching { out.channel.truncate(sizeBefore) }
            throw e
        }
        nextSeq++
        val important = record is TestResult || record is Event || record is RunStart ||
            record is RunStop || record is RunResume
        if (important || env.monoMs - lastSyncMono >= syncIntervalMs) sync(env.monoMs)
        return record
    }

    /** Forces pending bytes to disk (e.g. when the app is being backgrounded). */
    @Synchronized
    fun flush() {
        if (!closed) sync(clock.monoMs())
    }

    @Synchronized
    override fun close() {
        if (closed) return
        sync(clock.monoMs())
        out.close()
        closed = true
    }

    private fun sync(nowMono: Long) {
        out.flush()
        out.fd.sync()
        lastSyncMono = nowMono
        syncCount++
    }

    /**
     * Reads an existing file: finds the last valid seq and moves a cut-off last line to
     * `phone.jsonl.corrupt`, so appending continues on a clean line boundary.
     */
    private fun recover(): Recovery {
        if (!file.exists() || file.length() == 0L) return Recovery(0, false, false, null, 0)
        val bytes = file.readBytes()
        val lastNewline = bytes.lastIndexOf('\n'.code.toByte())
        val goodLength = lastNewline + 1
        val corruptBytes = bytes.size - goodLength
        if (corruptBytes > 0) {
            File(dir, "phone.jsonl.corrupt").appendBytes(bytes.copyOfRange(goodLength, bytes.size))
            RandomAccessFile(file, "rw").use { it.setLength(goodLength.toLong()) }
        }
        var lastSeq = 0L
        var hasStart = false
        var hasStop = false
        var lastBoot: String? = null
        val counts = mutableMapOf<Outcome, Int>()
        String(bytes, 0, goodLength, Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val r = try {
                RecordCodec.decode(line)
            } catch (e: InvalidRecordException) {
                return@forEach
            }
            if (r.runId != runId) return@forEach
            lastSeq = maxOf(lastSeq, r.seq)
            lastBoot = r.bootId
            if (r is RunStart) hasStart = true
            if (r is RunStop) hasStop = true
            if (r is TestResult) counts.merge(r.outcome, 1, Int::plus)
        }
        return Recovery(lastSeq, hasStart, hasStop, lastBoot, corruptBytes, counts)
    }
}
