package pt.ulr.probe

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pt.ulr.probe.core.path.PreflightRules
import pt.ulr.probe.core.run.GpsFix
import pt.ulr.probe.core.run.RadioReading
import pt.ulr.probe.platform.AndroidPreflight
import pt.ulr.probe.platform.AndroidRadioSource
import pt.ulr.probe.platform.AndroidGpsSource
import pt.ulr.probe.platform.CellularPath
import pt.ulr.probe.platform.Shell

/** What the dashboard shows when no run is feeding it: live readings and why a run can't start. */
data class DashboardState(
    val radio: RadioReading? = null,
    val operator: String? = null,
    val gps: GpsFix? = null,
    val cellIp: String? = null,
    val wifiConnected: Boolean = false,
    val serverReachable: Boolean? = null,
    val blockers: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    /** False until the first check has completed, so Start isn't enabled on stale data. */
    val checked: Boolean = false,
)

/**
 * Refreshes the dashboard every second while the screen is visible: radio and GPS readings,
 * Wi-Fi and cellular IP, and the same blockers that preflight uses. The server ping is slow,
 * so it runs every [pingEveryMs] and its result is reused in between.
 */
class DashboardMonitor(
    private val radio: AndroidRadioSource,
    private val gps: AndroidGpsSource,
    private val path: CellularPath,
    private val preflight: AndroidPreflight,
    private val server: () -> String,
    private val pingEveryMs: Long = 5_000,
) {
    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()
    private var job: Job? = null

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            var lastPing = 0L
            var reachable: Boolean? = null
            var pingedServer: String? = null
            while (isActive) {
                val now = System.currentTimeMillis()
                val srv = server()
                if (now - lastPing >= pingEveryMs || srv != pingedServer) {
                    reachable = withContext(Dispatchers.IO) { Shell.ping(srv) }
                    lastPing = now
                    pingedServer = srv
                }
                val reading = withTimeoutOrNull(2_000) { runCatching { radio.read() }.getOrNull() }
                val facts = preflight.facts(reachable, reading)
                _state.value = DashboardState(
                    radio = reading,
                    operator = radio.operatorName(),
                    gps = gps.latest(),
                    cellIp = path.cellIp,
                    wifiConnected = facts.wifiConnected,
                    serverReachable = reachable,
                    blockers = PreflightRules.blockers(facts, preflight.policyNow()),
                    warnings = PreflightRules.warnings(facts),
                    checked = true,
                )
                delay(1_000)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }
}
