package pt.ulr.probe.core.iperf

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** One iperf3 reporting interval, taken from the `sum` of an `interval` event. */
data class IntervalSample(
    val index: Int,
    val startS: Double,
    val endS: Double,
    val bytes: Long,
    val bps: Double,
    val omitted: Boolean,
    val retx: Int?,
    val cwnd: Long?,
    val rttMs: Double?,
) {
    val seconds: Double get() = endS - startS
}

/** What a single `--json-stream` line meant; returned by [IperfStreamParser.feed] for live display. */
sealed interface StreamEvent {
    data class Started(val version: String?, val extraData: String?, val localHost: String?) : StreamEvent
    data class Interval(val sample: IntervalSample) : StreamEvent
    data class Ended(val serverBps: Double?) : StreamEvent
    data class Error(val message: String) : StreamEvent
    data object Malformed : StreamEvent
}

/** Everything parsed from one iperf3 run, however it ended. */
data class IperfRun(
    val started: Boolean,
    val version: String?,
    val extraData: String?,
    val localHost: String?,
    /** All intervals in arrival order, including omitted ones. */
    val intervals: List<IntervalSample>,
    val ended: Boolean,
    val error: String?,
    /** Receiver-side bits/s reported by the server (`--get-server-output`), if present. */
    val serverBps: Double?,
    val malformedLines: Int,
)

/**
 * Incremental parser for `iperf3 --json-stream` output.
 *
 * Feed it lines as the process writes them. Every complete interval is kept even when the
 * process is killed mid-test, the last line is cut short, or no `end` event ever arrives.
 * Non-JSON lines (e.g. stderr leaking into stdout) are counted and skipped, never thrown.
 */
class IperfStreamParser {
    private val json = Json { ignoreUnknownKeys = true }
    private var started = false
    private var version: String? = null
    private var extraData: String? = null
    private var localHost: String? = null
    private val intervals = mutableListOf<IntervalSample>()
    private var ended = false
    private var error: String? = null
    private var serverBps: Double? = null
    private var malformed = 0

    fun feed(line: String): StreamEvent? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val obj = try {
            json.parseToJsonElement(trimmed) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return malformed()
        val event = (obj["event"] as? JsonPrimitive)?.contentOrNull ?: return malformed()
        val data = obj["data"]
        return when (event) {
            "start" -> onStart(data as? JsonObject ?: return malformed())
            "interval" -> onInterval(data as? JsonObject ?: return malformed())
            "end" -> onEnd(data as? JsonObject)
            "server_output_json" -> {
                serverBps = (data as? JsonObject)?.let(::serverBpsFrom) ?: serverBps
                null
            }
            // A server started without -J sends its human-readable report instead.
            "server_output_text" -> {
                serverBps = (data as? JsonPrimitive)?.contentOrNull?.let(::serverBpsFromText) ?: serverBps
                null
            }
            "error" -> {
                val msg = (data as? JsonPrimitive)?.contentOrNull ?: data.toString()
                error = msg
                StreamEvent.Error(msg)
            }
            else -> null
        }
    }

    fun result(): IperfRun = IperfRun(
        started = started,
        version = version,
        extraData = extraData,
        localHost = localHost,
        intervals = intervals.toList(),
        ended = ended,
        error = error,
        serverBps = serverBps,
        malformedLines = malformed,
    )

    private fun malformed(): StreamEvent {
        malformed++
        return StreamEvent.Malformed
    }

    private fun onStart(data: JsonObject): StreamEvent {
        started = true
        version = data.str("version")
        extraData = data.str("extra_data")
        localHost = (data["connected"] as? JsonArray)
            ?.firstOrNull()?.let { (it as? JsonObject)?.str("local_host") }
        return StreamEvent.Started(version, extraData, localHost)
    }

    private fun onInterval(data: JsonObject): StreamEvent {
        val sum = data["sum"] as? JsonObject ?: return malformed()
        val stream = (data["streams"] as? JsonArray)
            ?.firstOrNull() as? JsonObject
        val start = sum.dbl("start") ?: return malformed()
        val end = sum.dbl("end") ?: return malformed()
        val bytes = sum.lng("bytes") ?: return malformed()
        val sample = IntervalSample(
            index = intervals.size,
            startS = start,
            endS = end,
            bytes = bytes,
            bps = sum.dbl("bits_per_second") ?: 0.0,
            omitted = sum.bool("omitted") ?: false,
            retx = sum.int("retransmits"),
            // cwnd and RTT are per stream; with -P 1 the first stream is the whole test.
            cwnd = stream?.lng("snd_cwnd"),
            rttMs = stream?.dbl("rtt")?.let { it / 1000.0 },
        )
        intervals += sample
        return StreamEvent.Interval(sample)
    }

    private fun onEnd(data: JsonObject?): StreamEvent {
        ended = true
        val embedded = (data?.get("server_output_json") as? JsonObject)?.let(::serverBpsFrom)
        if (embedded != null) serverBps = embedded
        return StreamEvent.Ended(serverBps)
    }

    /** Receiver bits/s from the server's text summary; the [SUM] line wins when there are several streams. */
    private fun serverBpsFromText(text: String): Double? {
        val lines = text.lines().filter { it.trimEnd().endsWith("receiver") }
        val line = lines.lastOrNull { "[SUM]" in it } ?: lines.lastOrNull() ?: return null
        val m = RECEIVER_RATE.find(line) ?: return null
        val unit = when (m.groupValues[2]) { "K" -> 1e3; "M" -> 1e6; "G" -> 1e9; "T" -> 1e12; else -> 1.0 }
        return m.groupValues[1].toDoubleOrNull()?.times(unit)
    }

    private fun serverBpsFrom(server: JsonObject): Double? =
        ((server["end"] as? JsonObject)?.get("sum_received") as? JsonObject)?.dbl("bits_per_second")

    private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
    private fun JsonObject.str(key: String): String? = prim(key)?.contentOrNull
    private fun JsonObject.dbl(key: String): Double? = prim(key)?.doubleOrNull
    private fun JsonObject.lng(key: String): Long? = prim(key)?.longOrNull ?: prim(key)?.doubleOrNull?.toLong()
    private fun JsonObject.int(key: String): Int? = prim(key)?.intOrNull
    private fun JsonObject.bool(key: String): Boolean? = prim(key)?.booleanOrNull

    companion object {
        private val RECEIVER_RATE = Regex("""([\d.]+)\s+([KMGT]?)bits/sec\s+receiver""")

        /** Parses a whole captured output at once (tests, re-processing raw files). */
        fun parseAll(text: String): IperfRun {
            val p = IperfStreamParser()
            text.lineSequence().forEach { p.feed(it) }
            return p.result()
        }
    }
}
