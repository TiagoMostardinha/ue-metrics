package pt.ulr.probe.core.path

/**
 * Picks the IPv4 address iperf3 should bind to (`-B`) from the cellular network's addresses.
 * Skips IPv6, loopback and link-local (169.254/16) addresses.
 */
fun pickCellIpv4(addresses: List<String>): String? = addresses
    .map { it.removePrefix("/").substringBefore('/') }
    .firstOrNull { a ->
        val parts = a.split('.')
        parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true } &&
            !a.startsWith("127.") && !a.startsWith("169.254.")
    }

/** What preflight found on the phone. `null` means the check could not be made. */
data class PreflightFacts(
    val wifiConnected: Boolean,
    val cellIp: String?,
    /** The phone has mobile service (any technology). */
    val inService: Boolean,
    val nrRegistered: Boolean?,
    val plmn: String?,
    val gpsFixAgeMs: Long?,
    val serverReachable: Boolean?,
    val batteryPct: Int?,
    val charging: Boolean?,
    val thermalSevere: Boolean,
)

object PreflightRules {
    const val MIN_BATTERY_PCT = 20
    const val MAX_GPS_AGE_MS = 15_000L

    /** Problems that block a run, in the order they should be fixed. Empty means ready. */
    fun blockers(f: PreflightFacts, policy: NetworkPolicy): List<String> = buildList {
        if (f.wifiConnected) add("Wi-Fi is connected: turn it off so tests can only use the mobile network")
        if (!f.inService) add("No mobile service: check the SIM and that mobile data is on")
        else if (policy.requireNr && f.nrRegistered != true) {
            add("Not on 5G NR: turn off \"Require 5G NR\" in test settings to test on LTE")
        }
        if (policy.expectedPlmn != null && f.plmn != null && f.plmn != policy.expectedPlmn) {
            add("On network ${f.plmn}, but settings expect ${policy.expectedPlmn}: change or clear the PLMN in test settings")
        }
        if (f.inService && f.cellIp == null) add("Mobile data has no IPv4 address: check mobile data / APN")
        if (f.thermalSevere) add("Phone is too hot")
        if (f.batteryPct != null && f.batteryPct < MIN_BATTERY_PCT && f.charging != true) {
            add("Battery below ${MIN_BATTERY_PCT}%: connect the power bank")
        }
    }

    /** Problems worth showing that don't block a run. */
    fun warnings(f: PreflightFacts): List<String> = buildList {
        if (f.gpsFixAgeMs == null) add("No GPS fix yet")
        else if (f.gpsFixAgeMs > MAX_GPS_AGE_MS) add("GPS fix is ${f.gpsFixAgeMs / 1000} s old")
        // Ping is only a hint: many iperf3 servers drop ICMP but still accept tests, so it never blocks a run.
        if (f.serverReachable == false) add("iperf3 server does not answer ping: tests may fail if it is not reachable from this SIM")
        if (f.serverReachable == null) add("Could not check the iperf3 server")
    }
}
