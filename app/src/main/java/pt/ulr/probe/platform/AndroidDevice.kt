package pt.ulr.probe.platform

import android.content.Context
import android.os.Build
import android.os.SystemClock
import pt.ulr.probe.core.Clock
import pt.ulr.probe.core.run.DeviceInfoSource
import java.io.File

/** Wall time plus `elapsedRealtime()` (milliseconds since boot, keeps counting in deep sleep). */
object AndroidClock : Clock {
    override fun wallMs(): Long = System.currentTimeMillis()
    override fun monoMs(): Long = SystemClock.elapsedRealtime()
}

class AndroidDevice(private val context: Context) : DeviceInfoSource {
    /** First 8 hex characters of the kernel boot id; changes on every reboot. */
    private val bootId: String by lazy {
        runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim().replace("-", "").take(8) }
            .getOrNull()?.takeIf { it.isNotEmpty() }
            ?: ("t" + (System.currentTimeMillis() - SystemClock.elapsedRealtime()).toString(16))
    }

    override fun model(): String = "${Build.MANUFACTURER} ${Build.MODEL}"
    override fun android(): String = Build.VERSION.RELEASE
    override fun app(): String? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()
    override fun iperfVersion(): String = "3.20"
    override fun rooted(): Boolean = Shell.rooted()
    override fun bootId(): String = bootId
}
