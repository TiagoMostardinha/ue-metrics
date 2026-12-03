package pt.ulr.probe

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import pt.ulr.probe.core.run.ProcessIperfRunner
import pt.ulr.probe.core.run.RunController
import pt.ulr.probe.platform.AndroidClock
import pt.ulr.probe.platform.AndroidDevice
import pt.ulr.probe.platform.AndroidGpsSource
import pt.ulr.probe.platform.AndroidPreflight
import pt.ulr.probe.platform.AndroidRadioSource
import pt.ulr.probe.platform.AndroidSkipPolicy
import pt.ulr.probe.platform.CellularPath
import java.io.File

class UlrApp : Application() {
    val graph: Graph by lazy { Graph(this) }
}

val Context.graph: Graph get() = (applicationContext as UlrApp).graph

/** Wires the platform implementations to the core logic. One instance per process. */
class Graph(app: Application) {
    val settings = SettingsStore(app)

    /** Run files live here; copy them off with `adb pull` (see scripts/pull-runs.sh). */
    val runsDir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "runs").apply { mkdirs() }

    val path = CellularPath(app)
    val radio = AndroidRadioSource(app, path)
    val gps = AndroidGpsSource(app)
    val device = AndroidDevice(app)

    val preflight = AndroidPreflight(app, path, radio, gps,
        server = { settings.load().server }, expectedPlmn = { settings.expectedPlmn() })

    private val runner = ProcessIperfRunner(
        executable = File(app.applicationInfo.nativeLibraryDir, "libiperf3.so"),
        environment = mapOf(
            "LD_LIBRARY_PATH" to app.applicationInfo.nativeLibraryDir,
            "TMPDIR" to app.cacheDir.absolutePath,
            "HOME" to app.filesDir.absolutePath,
        ),
        clock = AndroidClock,
    )

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val controller = RunController(
        scope = scope,
        clock = AndroidClock,
        runsDir = runsDir,
        dev = settings::deviceId,
        expectedPlmn = settings::expectedPlmn,
        radio = radio,
        gps = gps,
        counters = path,
        runner = runner,
        preflight = preflight,
        device = device,
        skip = AndroidSkipPolicy(app, runsDir),
    )

    private var sensorsOn = false

    /** Starts the cellular request, radio callback and GPS updates (idempotent). */
    @Synchronized
    fun startSensors() {
        if (sensorsOn) return
        path.start()
        radio.start()
        gps.start()
        sensorsOn = true
    }

    @Synchronized
    fun stopSensors() {
        if (!sensorsOn) return
        gps.stop()
        radio.stop()
        path.stop()
        sensorsOn = false
    }
}
