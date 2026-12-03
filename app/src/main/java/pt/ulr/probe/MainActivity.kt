package pt.ulr.probe

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import pt.ulr.probe.core.run.LastTest
import pt.ulr.probe.core.run.LiveState
import pt.ulr.probe.core.run.RunState
import pt.ulr.probe.core.schema.Direction
import pt.ulr.probe.core.schema.Outcome
import pt.ulr.probe.core.ui.Display
import pt.ulr.probe.core.ui.SettingsForm
import pt.ulr.probe.service.ProbeService

/**
 * The single screen. Before a run: phone check, label and Start, plus test settings.
 * During a run: every value live, updated each second. After Stop: where the file is and how
 * to pull it. The screen only reads state; closing it never stops a run.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { ProbeScreen(this) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasSensorPermissions()) graph.acquireSensors("ui")
    }

    override fun onStop() {
        graph.releaseSensors("ui")
        super.onStop()
    }

    private fun hasSensorPermissions() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_PHONE_STATE)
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

private val PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.READ_PHONE_STATE,
    Manifest.permission.POST_NOTIFICATIONS,
)

@Composable
private fun ProbeScreen(activity: MainActivity) {
    val g = activity.graph
    val live by g.controller.live.collectAsStateWithLifecycle()
    var dim by remember { mutableStateOf(true) }
    var permissionsOk by remember { mutableStateOf(false) }
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        permissionsOk = r[Manifest.permission.ACCESS_FINE_LOCATION] == true && r[Manifest.permission.READ_PHONE_STATE] == true
        if (permissionsOk) g.acquireSensors("ui")
    }
    LaunchedEffect(Unit) { askPermissions.launch(PERMISSIONS) }
    val running = live.state != RunState.IDLE
    LaunchedEffect(running, dim) { activity.keepScreenOn(running, dim) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header(live)
        live.alert?.takeIf { running }?.let { AlertBanner(it) }
        if (!permissionsOk) {
            Text("Location and phone-state permissions are needed to read 5G and GPS values.", color = Color(0xFFFFB74D))
            OutlinedButton(onClick = { askPermissions.launch(PERMISSIONS) }) { Text("Grant permissions") }
        }
        if (running) {
            RunControls(live, onStop = { ProbeService.stop(activity) }, dim = dim, onDim = { dim = it })
            LiveValues(live)
        } else {
            IdlePanel(activity, live, permissionsOk)
        }
    }
}

@Composable
private fun Header(live: LiveState) {
    val (label, color) = when (live.state) {
        RunState.IDLE -> "Idle" to Color.Gray
        RunState.PREFLIGHT -> "Checking phone…" to Color(0xFF64B5F6)
        RunState.RUNNING -> "Running" to Color(0xFF81C784)
        RunState.STOPPING -> "Stopping after this test…" to Color(0xFFFFB74D)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ulr", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.padding(6.dp))
        Text(label, color = color, fontWeight = FontWeight.SemiBold)
    }
    live.runId?.let { Text("${it}${live.label?.let { l -> " · $l" } ?: ""}", style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun AlertBanner(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().background(Color(0xFFB71C1C)).padding(10.dp),
        color = Color.White,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun RunControls(live: LiveState, onStop: () -> Unit, dim: Boolean, onDim: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onStop, enabled = live.state == RunState.RUNNING || live.state == RunState.PREFLIGHT) {
            Text("Stop")
        }
        Text("Dim screen")
        Switch(checked = dim, onCheckedChange = onDim)
    }
}

@Composable
private fun LiveValues(live: LiveState) {
    val r = live.radio
    Section("5G radio") {
        Value("RAT / PLMN", "${r?.rat ?: "–"} / ${r?.plmn ?: "–"}")
        Value("PCI / NCI", "${r?.pci ?: "–"} / ${r?.nci ?: "–"}")
        Value("Band / NR-ARFCN", "${r?.band?.let { "n$it" } ?: "–"} / ${r?.nrarfcn ?: "–"}")
        Value("SS-RSRP", Display.dbm(r?.ssRsrp))
        Value("SS-RSRQ", Display.dbm(r?.ssRsrq, "dB"))
        Value("SS-SINR", Display.dbm(r?.ssSinr, "dB"))
        Value("Updated", Display.age(r?.ageMs))
    }
    Section("Throughput") {
        val now = live.currentDir?.let { d -> "${if (d == Direction.UL) "UL" else "DL"} ${Display.mbps(live.currentBps)}" }
        Value("Now", now ?: "between tests")
        LastTestRow("Last UL", live.lastUl)
        LastTestRow("Last DL", live.lastDl)
    }
    val gps = live.gps
    Section("GPS") {
        Value("Accuracy", gps?.accM?.let { "±%.0f m".format(it) } ?: "–")
        Value("Fix", Display.age(gps?.ageMs))
    }
    Section("Run file") {
        Value("Records", live.lastSeq.toString())
        Value("Size", Display.bytes(live.fileBytes))
        Value("Tests", live.counts.entries.sortedBy { it.key.ordinal }.joinToString { "${it.key.name} ${it.value}" }.ifEmpty { "–" })
    }
}

@Composable
private fun LastTestRow(name: String, t: LastTest?) {
    val color = when (t?.outcome) {
        null -> Color.Unspecified
        Outcome.OK -> Color(0xFF81C784)
        Outcome.OK_PARTIAL -> Color(0xFFFFF176)
        Outcome.COV_NO_SERVICE, Outcome.COV_DROP -> Color(0xFFE57373)
        else -> Color(0xFFFFB74D)
    }
    Value(name, t?.let { "${Display.mbps(it.bps)} (peak ${Display.mbps(it.peakBps)}) · ${it.outcome.name}" } ?: "–", color)
}

@Composable
private fun IdlePanel(activity: MainActivity, live: LiveState, permissionsOk: Boolean) {
    val g = activity.graph
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<Pair<List<String>, List<String>>?>(null) }

    live.error?.let { Text("Last run ended with an error: $it", color = Color(0xFFE57373)) }
    live.runId?.let { id ->
        Section("Last run") {
            Value("Run", id)
            Value("Records", "${live.lastSeq} · ${Display.bytes(live.fileBytes)}")
            Value("Tests", live.counts.entries.sortedBy { it.key.ordinal }.joinToString { "${it.key.name} ${it.value}" }.ifEmpty { "–" })
            Text("On the phone: ${live.filePath ?: "–"}", style = MaterialTheme.typography.bodySmall)
            Text("Copy to the computer: scripts/pull-runs.sh runs/", fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (live.preflightErrors.isNotEmpty()) {
        Section("Can't start") { live.preflightErrors.forEach { Text("• $it", color = Color(0xFFE57373)) } }
    }

    OutlinedButton(enabled = permissionsOk && !checking, onClick = {
        checking = true
        scope.launch {
            val blockers = g.preflight.check()
            check = blockers to g.preflight.lastWarnings
            checking = false
        }
    }) { Text(if (checking) "Checking…" else "Check phone") }
    check?.let { (blockers, warnings) ->
        Section("Phone check") {
            if (blockers.isEmpty()) Text("Ready to start", color = Color(0xFF81C784))
            blockers.forEach { Text("• $it", color = Color(0xFFE57373)) }
            warnings.forEach { Text("• $it", color = Color(0xFFFFB74D)) }
        }
    }

    OutlinedTextField(value = label, onValueChange = { label = it.take(60) }, label = { Text("Label (e.g. gNB config)") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Button(enabled = permissionsOk, modifier = Modifier.fillMaxWidth().height(56.dp),
        onClick = { ProbeService.start(activity, label.trim().ifEmpty { null }) }) {
        Text("Start run", fontSize = 18.sp)
    }
    SettingsSection(activity)
}

@Composable
private fun SettingsSection(activity: MainActivity) {
    val store = activity.graph.settings
    var open by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf(SettingsForm.from(store.load(), store.deviceId(), store.policy())) }
    var message by remember { mutableStateOf<String?>(null) }

    OutlinedButton(onClick = { open = !open }) { Text(if (open) "Hide test settings" else "Test settings") }
    if (!open) return
    Section("Test settings") {
        Field("iperf3 server", form.server) { form = form.copy(server = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("DL port", form.dlPort, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(dlPort = it) }
            Field("UL port", form.ulPort, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(ulPort = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("UL s", form.ulS, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(ulS = it) }
            Field("DL s", form.dlS, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(dlS = it) }
            Field("Omit s", form.omitS, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(omitS = it) }
            Field("Streams", form.streams, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(streams = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Device id", form.dev, modifier = Modifier.weight(1f)) { form = form.copy(dev = it) }
            Field("PLMN (empty = any)", form.plmn, numeric = true, modifier = Modifier.weight(1f)) { form = form.copy(plmn = it) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Require 5G NR", Modifier.weight(1f))
            Switch(checked = form.requireNr, onCheckedChange = { form = form.copy(requireNr = it) })
        }
        Button(onClick = {
            form.parse()
                .onSuccess {
                    store.save(it.settings)
                    store.setDeviceId(it.dev)
                    store.setPolicy(it.plmn, it.requireNr)
                    message = "Saved. Used from the next run."
                }
                .onFailure { message = it.message }
        }) { Text("Save") }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    numeric: Boolean = false,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true, modifier = modifier,
    keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
)

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun Value(name: String, value: String, color: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth()) {
        Text(name, Modifier.weight(1f), color = Color.Gray)
        Text(value, color = color, fontFamily = FontFamily.Monospace)
    }
}
