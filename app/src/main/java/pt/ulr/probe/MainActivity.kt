package pt.ulr.probe

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pt.ulr.probe.core.run.GpsFix
import pt.ulr.probe.core.run.LastTest
import pt.ulr.probe.core.run.LiveState
import pt.ulr.probe.core.run.RadioFields
import pt.ulr.probe.core.run.RunState
import pt.ulr.probe.core.schema.Direction
import pt.ulr.probe.core.schema.Outcome
import pt.ulr.probe.core.ui.Display
import pt.ulr.probe.core.ui.SettingsForm
import pt.ulr.probe.service.ProbeService
import java.util.Locale

/**
 * One dashboard: UL and DL speed gauges, mobile network and GPS boxes, Start/Stop, and a status
 * box that says exactly why a run can't start. Everything updates live; nothing hides behind a
 * button. The screen only reads state; closing it never stops a run.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Bg)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { Dashboard(this) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A run cut off by an app update or force-stop is closed so its file is complete.
        graph.controller.closeInterrupted()
        if (hasSensorPermissions()) startLive()
    }

    override fun onStop() {
        graph.dashboard.stop()
        graph.releaseSensors("ui")
        super.onStop()
    }

    fun startLive() {
        graph.acquireSensors("ui")
        graph.dashboard.start(graph.scope)
    }

    fun hasSensorPermissions() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_PHONE_STATE)
        .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Keeps the screen on (optionally dimmed) while a run is active, so Android doesn't throttle sampling. */
    fun keepScreenOn(on: Boolean, dim: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            screenBrightness = if (on && dim) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }
}

private val Bg = Color(0xFF101418)
private val CardBg = Color(0xFF1B2128)
private val Muted = Color(0xFF8A96A3)
private val Good = Color(0xFF66BB6A)
private val Warn = Color(0xFFFFB74D)
private val Bad = Color(0xFFEF5350)
private val UlColor = Color(0xFF4FC3F7)
private val DlColor = Color(0xFFBA68C8)

private val PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.READ_PHONE_STATE,
    Manifest.permission.POST_NOTIFICATIONS,
)

@Composable
private fun Dashboard(activity: MainActivity) {
    val g = activity.graph
    val live by g.controller.live.collectAsStateWithLifecycle()
    val dash by g.dashboard.state.collectAsStateWithLifecycle()
    var permissionsOk by remember { mutableStateOf(activity.hasSensorPermissions()) }
    var dim by remember { mutableStateOf(true) }
    var label by remember { mutableStateOf("") }
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsOk = activity.hasSensorPermissions()
        if (permissionsOk) activity.startLive()
    }
    LaunchedEffect(Unit) { if (!permissionsOk) askPermissions.launch(PERMISSIONS) }

    val running = live.state != RunState.IDLE
    LaunchedEffect(running, dim) { activity.keepScreenOn(running, dim) }

    // During a run the run loop's own readings are shown; otherwise the dashboard monitor's.
    val radio = if (running) live.radio else dash.radio?.fields
    val gps = if (running) live.gps else dash.gps
    val canStart = !running && permissionsOk && dash.checked && dash.blockers.isEmpty()

    Column(
        // Android 15+ draws edge to edge: keep content clear of the status and navigation bars.
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TitleRow(live)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpeedGauge("UL", UlColor, live, Direction.UL, Modifier.weight(1f))
            SpeedGauge("DL", DlColor, live, Direction.DL, Modifier.weight(1f))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NetworkBox(radio, dash, Modifier.weight(1.25f))
            GpsBox(gps, Modifier.weight(1f))
        }

        if (!running) {
            OutlinedTextField(
                value = label, onValueChange = { label = it.take(60) }, singleLine = true,
                label = { Text("Run label (e.g. gNB config)") }, modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { ProbeService.start(activity, label.trim().ifEmpty { null }) },
                enabled = canStart,
                colors = ButtonDefaults.buttonColors(containerColor = Good),
                modifier = Modifier.weight(1f).height(56.dp),
            ) { Text("Start", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Button(
                onClick = { ProbeService.stop(activity) },
                enabled = live.state == RunState.RUNNING || live.state == RunState.PREFLIGHT,
                colors = ButtonDefaults.buttonColors(containerColor = Bad),
                modifier = Modifier.weight(1f).height(56.dp),
            ) { Text("Stop", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        }
        if (running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Dim screen while running", color = Muted, modifier = Modifier.weight(1f))
                Switch(checked = dim, onCheckedChange = { dim = it })
            }
        }

        StatusBox(live, dash, permissionsOk, running, onGrant = { askPermissions.launch(PERMISSIONS) })
        RunFileBox(live)
        SettingsSection(activity, enabled = !running)
    }
}

@Composable
private fun TitleRow(live: LiveState) {
    val (text, color) = when (live.state) {
        RunState.IDLE -> "Idle" to Muted
        RunState.PREFLIGHT -> "Checking…" to UlColor
        RunState.RUNNING -> "Running" to Good
        RunState.STOPPING -> "Stopping after this test" to Warn
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ulr", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(text, color = color, fontWeight = FontWeight.SemiBold)
    }
    if (live.runId != null && live.state != RunState.IDLE) {
        Text(live.runId + (live.label?.let { " · $it" } ?: ""), color = Muted, fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Half-ring speed gauge: live value while that direction is testing, otherwise the last result. */
@Composable
private fun SpeedGauge(name: String, color: Color, live: LiveState, dir: Direction, modifier: Modifier) {
    val last: LastTest? = if (dir == Direction.UL) live.lastUl else live.lastDl
    val testingNow = live.currentDir == dir
    // While a test warms up (omitted first second) keep showing the last result instead of a blank.
    val bps = if (testingNow) live.currentBps ?: last?.bps else last?.bps
    var scaleMax by remember { mutableDoubleStateOf(Display.gaugeMaxBps(0.0)) }
    val peak = listOfNotNull(bps, last?.peakBps).maxOrNull() ?: 0.0
    if (peak > scaleMax) scaleMax = Display.gaugeMaxBps(peak)

    BoxCard(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.6f), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                val stroke = size.minDimension * 0.10f
                val d = minOf(size.width, size.height * 1.6f) - stroke
                val topLeft = Offset((size.width - d) / 2, stroke / 2)
                val arc = Size(d, d)
                drawArc(Color(0xFF2A323B), 160f, 220f, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                val frac = ((bps ?: 0.0) / scaleMax).coerceIn(0.0, 1.0).toFloat()
                if (frac > 0f) {
                    drawArc(color, 160f, 220f * frac, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(bps?.let { String.format(Locale.ROOT, "%.1f", it / 1e6) } ?: "–",
                    fontSize = 28.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Text("Mbps", color = Muted, fontSize = 11.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, color = color, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(if (testingNow) "live" else last?.let { "last" } ?: "no test yet", color = Muted, fontSize = 12.sp)
        }
        last?.let {
            Text("peak ${Display.mbps(it.peakBps)}", color = Muted, fontSize = 12.sp)
            Text(it.outcome.name, color = outcomeColor(it.outcome), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Text("scale 0–${(scaleMax / 1e6).toInt()} Mbps", color = Muted, fontSize = 10.sp)
    }
}

@Composable
private fun NetworkBox(r: RadioFields?, dash: DashboardState, modifier: Modifier) {
    BoxCard(modifier) {
        Text("Mobile network", fontWeight = FontWeight.Bold)
        Line("Operator", dash.operator ?: "–")
        Line("PLMN", r?.plmn ?: "–")
        Line("RAT", r?.rat ?: "–", if (r?.rat?.startsWith("NR") == true) Good else if (r?.rat == null) Bad else Warn)
        Line("PCI", r?.pci?.toString() ?: "–")
        Line("Band", r?.band?.let { "n$it" } ?: "–")
        Line("RSRP", Display.dbm(r?.ssRsrp), levelColor(Display.rsrpLevel(r?.ssRsrp)))
        Line("RSRQ", Display.dbm(r?.ssRsrq, "dB"))
        Line("SINR", Display.dbm(r?.ssSinr, "dB"))
        Line("Data", r?.dataState ?: "–", if (r?.dataState == "CONNECTED") Good else Warn)
        Line("IP", dash.cellIp ?: "–", if (dash.cellIp == null) Bad else Color.Unspecified)
        Line("Wi-Fi", if (dash.wifiConnected) "ON" else "off", if (dash.wifiConnected) Bad else Good)
        Line("Updated", Display.age(r?.ageMs), if ((r?.ageMs ?: Long.MAX_VALUE) > 2_000) Warn else Muted)
    }
}

@Composable
private fun GpsBox(gps: GpsFix?, modifier: Modifier) {
    val fresh = gps?.lat != null && (gps.ageMs ?: Long.MAX_VALUE) <= 5_000
    BoxCard(modifier) {
        Text("GPS", fontWeight = FontWeight.Bold)
        Line("Fix", if (gps?.lat == null) "none" else if (fresh) "OK" else "stale", if (fresh) Good else Bad)
        Line("Satellites", gps?.satsVisible?.let { "${gps.satsUsed ?: 0} / $it" } ?: "–",
            if ((gps?.satsUsed ?: 0) >= 4) Good else Warn)
        Line("Lat", gps?.lat?.let { String.format(Locale.ROOT, "%.5f", it) } ?: "–")
        Line("Lon", gps?.lon?.let { String.format(Locale.ROOT, "%.5f", it) } ?: "–")
        Line("Height", gps?.altM?.let { String.format(Locale.ROOT, "%.0f m", it) } ?: "–")
        Line("Accuracy", gps?.accM?.let { String.format(Locale.ROOT, "±%.0f m", it) } ?: "–",
            if ((gps?.accM ?: 99.0) <= 25.0) Good else Warn)
        Line("Speed", gps?.spdMps?.let { String.format(Locale.ROOT, "%.1f m/s", it) } ?: "–")
        Line("Updated", Display.age(gps?.ageMs))
    }
}

@Composable
private fun StatusBox(live: LiveState, dash: DashboardState, permissionsOk: Boolean, running: Boolean, onGrant: () -> Unit) {
    val errors = buildList {
        if (!permissionsOk) add("Location and phone permissions are missing: the app can't read 5G or GPS.")
        live.error?.let { add("Last run stopped with an error: $it") }
        live.preflightErrors.forEach { add("Start was refused: $it") }
        if (running) live.alert?.let { add(it) } else if (permissionsOk) addAll(dash.blockers)
    }
    val warnings = if (running || !permissionsOk) emptyList() else dash.warnings
    BoxCard(Modifier.fillMaxWidth()) {
        Text("Status", fontWeight = FontWeight.Bold)
        when {
            !permissionsOk -> {}
            !running && !dash.checked -> Text("Checking the phone…", color = Muted)
            errors.isEmpty() && warnings.isEmpty() -> Text(if (running) "All good" else "Ready to start", color = Good)
        }
        errors.forEach { Text("● $it", color = Bad, fontSize = 14.sp) }
        warnings.forEach { Text("● $it", color = Warn, fontSize = 14.sp) }
        if (!permissionsOk) TextButton(onClick = onGrant) { Text("Grant permissions") }
    }
}

@Composable
private fun RunFileBox(live: LiveState) {
    if (live.runId == null) return
    BoxCard(Modifier.fillMaxWidth()) {
        Text(if (live.state == RunState.IDLE) "Last run" else "Run file", fontWeight = FontWeight.Bold)
        Line("Records", "${live.lastSeq} · ${Display.bytes(live.fileBytes)}")
        Line("Tests", live.counts.entries.sortedBy { it.key.ordinal }.joinToString { "${it.key.name} ${it.value}" }.ifEmpty { "–" })
        if (live.state == RunState.IDLE) {
            Text("Copy to the computer: scripts/pull-runs.sh runs/", color = Muted, fontSize = 12.sp,
                fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun SettingsSection(activity: MainActivity, enabled: Boolean) {
    val store = activity.graph.settings
    var open by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf(SettingsForm.from(store.load(), store.deviceId(), store.policy())) }
    var message by remember { mutableStateOf<String?>(null) }

    TextButton(onClick = { open = !open }) { Text(if (open) "Hide test settings" else "Test settings") }
    if (!open) return
    BoxCard(Modifier.fillMaxWidth()) {
        Field("iperf3 server", form.server, enabled) { form = form.copy(server = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("DL port", form.dlPort, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(dlPort = it) }
            Field("UL port", form.ulPort, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(ulPort = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("UL s", form.ulS, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(ulS = it) }
            Field("DL s", form.dlS, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(dlS = it) }
            Field("Omit", form.omitS, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(omitS = it) }
            Field("Streams", form.streams, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(streams = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Device id", form.dev, enabled, modifier = Modifier.weight(1f)) { form = form.copy(dev = it) }
            Field("PLMN (empty = any)", form.plmn, enabled, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(plmn = it) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Require 5G NR", Modifier.weight(1f))
            Switch(checked = form.requireNr, enabled = enabled, onCheckedChange = { form = form.copy(requireNr = it) })
        }
        Button(enabled = enabled, onClick = {
            form.parse()
                .onSuccess {
                    store.save(it.settings)
                    store.setDeviceId(it.dev)
                    store.setPolicy(it.plmn, it.requireNr)
                    message = "Saved."
                }
                .onFailure { message = it.message }
        }) { Text("Save") }
        if (!enabled) Text("Settings can be changed when no run is active.", color = Muted, fontSize = 12.sp)
        message?.let { Text(it, color = if (it == "Saved.") Good else Bad, fontSize = 13.sp) }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    enabled: Boolean,
    numeric: Boolean = false,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true, enabled = enabled,
    modifier = modifier,
    keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
)

@Composable
private fun BoxCard(modifier: Modifier, content: @Composable () -> Unit) {
    Card(modifier, shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = CardBg)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) { content() }
    }
}

@Composable
private fun Line(name: String, value: String, color: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth()) {
        Text(name, color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

private fun levelColor(level: Int?): Color = when (level) {
    2 -> Good
    1 -> Warn
    0 -> Bad
    else -> Color.Unspecified
}

private fun outcomeColor(o: Outcome): Color = when (o) {
    Outcome.OK -> Good
    Outcome.OK_PARTIAL -> Color(0xFFFFF176)
    Outcome.COV_NO_SERVICE, Outcome.COV_DROP -> Bad
    else -> Warn
}
