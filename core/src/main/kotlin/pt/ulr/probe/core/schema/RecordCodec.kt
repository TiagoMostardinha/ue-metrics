package pt.ulr.probe.core.schema

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import pt.ulr.probe.core.SCHEMA_VERSION

/** Encodes and decodes JSONL lines, and checks the rules the type system can't express. */
object RecordCodec {
    private val DEV_ID = Regex("^[a-z0-9-]{1,32}$")
    private val ISO_UTC_MS = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$""")

    val json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    fun encode(record: Record): String = json.encodeToString(Record.serializer(), record)

    /** Parses and validates one line; throws [InvalidRecordException] on any problem. */
    fun decode(line: String): Record {
        val record = try {
            json.decodeFromString(Record.serializer(), line)
        } catch (e: SerializationException) {
            throw InvalidRecordException(e.message ?: "unparsable record", e)
        } catch (e: IllegalArgumentException) {
            throw InvalidRecordException(e.message ?: "unparsable record", e)
        }
        validate(record)
        return record
    }

    fun validate(record: Record) {
        fun fail(msg: String): Nothing = throw InvalidRecordException(msg)
        if (record.v != SCHEMA_VERSION) fail("unsupported schema version ${record.v}")
        if (!DEV_ID.matches(record.dev)) fail("bad dev '${record.dev}'")
        if (record.runId.isBlank()) fail("blank run_id")
        if (record.seq < 1) fail("seq must be >= 1, was ${record.seq}")
        if (!ISO_UTC_MS.matches(record.ts)) fail("ts must be UTC ISO-8601 with ms, was '${record.ts}'")
        if (record.monoMs < 0) fail("mono_ms must be >= 0")
        if (record.bootId.isBlank()) fail("blank boot_id")
        when (record) {
            is Interval -> {
                if (record.bytes < 0) fail("bytes must be >= 0")
                if (record.bps < 0) fail("bps must be >= 0")
            }
            is TestResult -> {
                if (!ISO_UTC_MS.matches(record.tStart)) fail("t_start must be UTC ISO-8601 with ms, was '${record.tStart}'")
                if (record.durS < 0) fail("dur_s must be >= 0")
                if (record.nIv < 0) fail("n_iv must be >= 0")
                record.errorDetail?.let { if (it.length > 512) fail("error_detail longer than 512") }
            }
            is RunStop -> if (record.finalSeq != record.seq) fail("final_seq must equal the run_stop seq")
            else -> Unit
        }
    }
}

class InvalidRecordException(message: String, cause: Throwable? = null) : Exception(message, cause)
