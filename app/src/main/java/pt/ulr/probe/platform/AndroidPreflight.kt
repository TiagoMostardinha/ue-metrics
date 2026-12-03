package pt.ulr.probe.platform

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pt.ulr.probe.core.outcome.Service
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.path.PreflightFacts
import pt.ulr.probe.core.path.PreflightRules
import pt.ulr.probe.core.run.GpsSource
import pt.ulr.probe.core.run.Preflight
import pt.ulr.probe.core.run.RadioReading
import pt.ulr.probe.core.run.RadioSource

/**
 * Checks the phone before a run. If Wi-Fi is on and the phone is rooted, it is switched off
 * first (`svc wifi disable`); otherwise the user is asked to turn it off.
 */
class AndroidPreflight(
    context: Context,
    private val path: CellularPath,
    private val radio: RadioSource,
    private val gps: GpsSource,
    private val server: () -> String,
    private val policy: () -> NetworkPolicy,
) : Preflight {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    /** Warnings from the last check, for the UI. */
    @Volatile var lastWarnings: List<String> = emptyList()
        private set

    override suspend fun check(): List<String> = withContext(Dispatchers.IO) {
        if (path.wifiConnected() && Shell.su("svc wifi disable")) {
            // Give the cellular network a moment to become the default.
            repeat(10) { if (path.wifiConnected()) delay(500) }
        }
        val facts = facts(Shell.ping(server()))
        lastWarnings = PreflightRules.warnings(facts)
        PreflightRules.blockers(facts, policy())
    }

    /** Current facts without side effects; [serverReachable] comes from the caller (ping is slow). */
    suspend fun facts(serverReachable: Boolean?, knownReading: RadioReading? = null): PreflightFacts {
        val reading = knownReading ?: withTimeoutOrNull(2_000) { runCatching { radio.read() }.getOrNull() }
        return PreflightFacts(
            wifiConnected = path.wifiConnected(),
            cellIp = path.cellIp,
            inService = reading?.check?.service == Service.IN_SERVICE,
            nrRegistered = reading?.let { it.check.isNr == true && !it.check.positivelyNoService },
            plmn = reading?.check?.plmn,
            gpsFixAgeMs = gps.latest()?.ageMs,
            serverReachable = serverReachable,
            batteryPct = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 },
            charging = battery.isCharging,
            thermalSevere = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE,
        )
    }

    fun policyNow(): NetworkPolicy = policy()
}
