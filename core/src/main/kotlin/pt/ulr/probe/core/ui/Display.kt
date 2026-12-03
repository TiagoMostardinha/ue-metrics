package pt.ulr.probe.core.ui

import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.schema.TestSettings
import java.util.Locale

/** Text formatting for the live screen (kept here so it is unit-tested). */
object Display {
    fun mbps(bps: Double?): String = bps?.let { String.format(Locale.ROOT, "%.2f Mbps", it / 1e6) } ?: "–"

    fun dbm(v: Double?, unit: String = "dBm"): String = v?.let { String.format(Locale.ROOT, "%.0f %s", it, unit) } ?: "–"

    fun age(ms: Long?): String = when {
        ms == null -> "no data"
        ms < 1_000 -> "now"
        ms < 60_000 -> "${ms / 1000} s ago"
        else -> "${ms / 60_000} min ago"
    }

    /** Full-scale value for a speed gauge: the smallest "nice" step at or above [bps]. */
    fun gaugeMaxBps(bps: Double): Double =
        GAUGE_STEPS_MBPS.firstOrNull { it * 1e6 >= bps }?.times(1e6) ?: (bps * 1.2)

    private val GAUGE_STEPS_MBPS = listOf(5.0, 10.0, 25.0, 50.0, 100.0, 250.0, 500.0, 1000.0, 2500.0)

    /** RSRP quality band for colouring: 2 good, 1 fair, 0 poor, null unknown. */
    fun rsrpLevel(dbm: Double?): Int? = when {
        dbm == null -> null
        dbm >= -90 -> 2
        dbm >= -105 -> 1
        else -> 0
    }

    fun bytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", n / 1024.0)
        else -> String.format(Locale.ROOT, "%.1f MB", n / (1024.0 * 1024))
    }
}

/** Settings as typed in the form; [parse] turns them into [TestSettings] or a list of errors. */
data class SettingsForm(
    val server: String,
    val dlPort: String,
    val ulPort: String,
    val ulS: String,
    val dlS: String,
    val omitS: String,
    val streams: String,
    val dev: String,
    val plmn: String,
    val requireNr: Boolean,
) {
    data class Parsed(val settings: TestSettings, val dev: String, val plmn: String, val requireNr: Boolean)

    fun parse(): Result<Parsed> {
        val errors = mutableListOf<String>()
        fun int(name: String, v: String, range: IntRange): Int {
            val n = v.trim().toIntOrNull()
            if (n == null || n !in range) errors += "$name must be ${range.first}–${range.last}"
            return n ?: range.first
        }
        val host = server.trim()
        if (!Regex("^[A-Za-z0-9.:-]{1,253}$").matches(host)) errors += "Server must be an IP address or host name"
        val dl = int("DL port", dlPort, 1..65535)
        val ul = int("UL port", ulPort, 1..65535)
        if (dl == ul) errors += "DL and UL ports must differ (one iperf3 server per direction)"
        val settings = TestSettings(
            server = host,
            dlPort = dl,
            ulPort = ul,
            ulS = int("UL seconds", ulS, 1..60),
            dlS = int("DL seconds", dlS, 1..60),
            omitS = int("Omit seconds", omitS, 0..10),
            streams = int("Streams", streams, 1..16),
        )
        val d = dev.trim()
        if (!Regex("^[a-z0-9-]{1,32}$").matches(d)) errors += "Device id: lowercase letters, digits and dashes (max 32)"
        val p = plmn.trim()
        if (p.isNotEmpty() && !Regex("^\\d{5,6}$").matches(p)) errors += "PLMN must be MCC+MNC (5 or 6 digits), or empty"
        return if (errors.isEmpty()) Result.success(Parsed(settings, d, p, requireNr))
        else Result.failure(IllegalArgumentException(errors.joinToString("\n")))
    }

    companion object {
        fun from(s: TestSettings, dev: String, policy: NetworkPolicy) = SettingsForm(
            s.server, s.dlPort.toString(), s.ulPort.toString(), s.ulS.toString(), s.dlS.toString(),
            s.omitS.toString(), s.streams.toString(), dev, policy.expectedPlmn ?: "", policy.requireNr,
        )
    }
}
