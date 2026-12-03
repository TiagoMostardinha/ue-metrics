package pt.ulr.probe.platform

import android.content.Context
import android.os.PowerManager
import pt.ulr.probe.core.run.SkipPolicy
import java.io.File

/** Skips tests when the phone is overheating or storage is nearly full; the slot still gets a row. */
class AndroidSkipPolicy(context: Context, private val runsDir: File) : SkipPolicy {
    private val power = context.getSystemService(PowerManager::class.java)

    override fun skipReason(): String? = when {
        power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> "thermal_severe"
        runsDir.usableSpace in 0 until MIN_FREE_BYTES -> "storage_low"
        else -> null
    }

    override fun thermalThrottling(): Boolean = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE

    private companion object {
        const val MIN_FREE_BYTES = 100L * 1024 * 1024
    }
}
