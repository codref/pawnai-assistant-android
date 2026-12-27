package com.pawnai.assistant.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sensors.Mark
import com.pawnai.assistant.sensors.MarkKind
import com.pawnai.assistant.sensors.SensorPermissions
import com.pawnai.assistant.ui.Pawn
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sensor recording: the switch, permissions, retention, and the marked places. */
@Composable
fun SensorSettingsScreen(app: AppContainer) {
    val host = app.sensors
    val context = LocalContext.current
    val prefs by host.settings.collectAsState()
    val status by host.status.collectAsState()
    val error by host.error.collectAsState()
    val marksVersion by host.marksVersion.collectAsState()
    val scope = rememberCoroutineScope()
    var resumed by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var marks by remember { mutableStateOf(emptyList<Mark>()) }
    var deleting by remember { mutableStateOf<Mark?>(null) }
    var clearing by remember { mutableStateOf(false) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumed++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(marksVersion) { marks = withContext(Dispatchers.IO) { host.marks() } }

    // Re-read after system dialogs and settings pages.
    val fine = remember(resumed) { SensorPermissions.hasFine(context) }
    val coarse = remember(resumed) { SensorPermissions.hasLocation(context) }
    val background = remember(resumed) { SensorPermissions.hasBackground(context) }
    val activity = remember(resumed) { SensorPermissions.hasActivity(context) }

    fun turnOn() = scope.launch {
        message = runCatching { host.setEnabled(true) }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
    }
    val backgroundAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumed++ }
    val activityAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumed++ }
    val locationAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        resumed++
        if (result.values.any { it }) {
            turnOn()
            if (!SensorPermissions.hasActivity(context)) activityAsk.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        } else message = "Location permission denied: sensor recording left off."
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Logs location, motion (still / walking / vehicle), steps, pressure and temperature on the phone. " +
                "The GPS is on only while you move. Parking marks work with logging off too: " +
                "\"ho parcheggiato qui\", \"dove ho parcheggiato?\", \"ricorda questo posto come palestra\".",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sensor recording", color = Pawn.Text, modifier = Modifier.weight(1f))
            Switch(checked = prefs.enabled, onCheckedChange = { v ->
                message = null
                if (v && !coarse) locationAsk.launch(SensorPermissions.foreground.toTypedArray())
                else scope.launch { message = runCatching { host.setEnabled(v) }.exceptionOrNull()?.message }
            })
        }
        (message ?: error)?.let { Text(it, color = Pawn.Amber, fontSize = 13.sp) }
        if (prefs.enabled) {
            Text(
                listOfNotNull(
                    if (status.running) "running" else "not running",
                    status.motion.wire + if (status.gps) " · gps on" else " · gps off",
                    "${status.samples} samples today",
                    status.steps?.let { "step counter $it" },
                    status.pressureHpa?.let { "%.0f hPa".format(it) },
                    status.tempC?.let { "%.1f °C".format(it) },
                ).joinToString(" · "),
                color = Pawn.Text, fontSize = 13.sp,
            )
            if (status.running && status.locationOff) {
                Text("The phone's location is switched off: nothing is logged until you turn it on.", color = Pawn.Amber, fontSize = 13.sp)
            }
            status.lastFix?.let { f ->
                Text("last fix ${time(f.ts)} · ±${f.accuracyM?.toInt() ?: "?"} m", color = Pawn.Muted, fontSize = 12.sp)
            }
        }

        SectionHeader("Permissions")
        PermissionLine("Precise location", fine, if (coarse && !fine) "approximate only: parking spots will be off by hundreds of metres" else null) {
            locationAsk.launch(SensorPermissions.foreground.toTypedArray())
        }
        PermissionLine("Location all the time", background, "without it, logging restarts only when you open Pawn") {
            if (coarse) backgroundAsk.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            else locationAsk.launch(SensorPermissions.foreground.toTypedArray())
        }
        PermissionLine("Physical activity", activity, "needed for the step counter") {
            activityAsk.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }

        SectionHeader("Parking")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Detect parking automatically (beta)", color = Pawn.Text)
                Text(
                    "After a drive of 3+ minutes followed by a minute of walking, the spot is saved. " +
                        "Getting off a bus looks the same; a parking you mark yourself always wins.",
                    color = Pawn.Muted, fontSize = 12.sp,
                )
            }
            Switch(checked = prefs.autoParking, enabled = prefs.enabled, onCheckedChange = { host.setAutoParking(it) })
        }

        SectionHeader("Pawn server")
        Text(
            "To share with pawn-server, turn on \"Movement\" (a summary every 15 minutes) and \"Parking & places\" " +
                "in Settings → Phone bridge. Nothing leaves the phone otherwise.",
            color = Pawn.Muted, fontSize = 12.sp,
        )

        SectionHeader("Retention")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Keep samples for", color = Pawn.Text, modifier = Modifier.weight(1f))
            for (d in listOf(30, 90, 365)) {
                TextButton(onClick = { host.setRetentionDays(d) }) {
                    Text("$d d", color = if (prefs.retentionDays == d) Pawn.Cyan else Pawn.Muted)
                }
            }
        }
        TextButton(onClick = { clearing = true }) { Text("Delete all samples", color = Pawn.Fault) }

        SectionHeader("Marked places")
        if (marks.isEmpty()) Text("None yet. Say \"ho parcheggiato qui\" or use \"Mark parking\" in the notification.", color = Pawn.Muted, fontSize = 13.sp)
        for (m in marks) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    (if (m.kind == MarkKind.PARKING) "🅿 parking" + (if (m.auto) " (detected)" else "") else "◎ ${m.label ?: "place"}") + " · " + time(m.ts),
                    color = Pawn.Text,
                )
                Text(
                    listOfNotNull(m.address, "%.5f, %.5f".format(Locale.ROOT, m.lat, m.lon), m.accuracyM?.let { "±${it.toInt()} m" }).joinToString(" · "),
                    color = Pawn.Muted, fontSize = 12.sp,
                )
                Row {
                    TextButton(onClick = {
                        val geo = Uri.parse("geo:${m.lat},${m.lon}?q=${m.lat},${m.lon}(${Uri.encode(m.label ?: "Parking")})")
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geo)) }
                            .onFailure { message = "No map app to open it." }
                    }) { Text("Open map", color = Pawn.Cyan) }
                    TextButton(onClick = { deleting = m }) { Text("Delete", color = Pawn.Muted) }
                }
            }
        }
    }

    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = { TextButton(onClick = { scope.launch(Dispatchers.IO) { host.deleteMark(m.id) }; deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            title = { Text("Delete this mark?") },
            text = { Text(m.address ?: m.label ?: "This place will be forgotten.") },
        )
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        confirmButton = { TextButton(onClick = { scope.launch(Dispatchers.IO) { host.store.clearSamples() }; clearing = false }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
        title = { Text("Delete all samples?") },
        text = { Text("The location and sensor log on this phone is erased. Marked places are kept.") },
    )
}

@Composable
private fun PermissionLine(title: String, granted: Boolean, hint: String?, onGrant: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Pawn.Text)
            if (!granted && hint != null) Text(hint, color = Pawn.Amber, fontSize = 12.sp)
        }
        if (granted) Text("✓", color = Pawn.Speak) else TextButton(onClick = onGrant) { Text("Allow", color = Pawn.Cyan) }
    }
}

private fun time(ts: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts))
