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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sensors.Mark
import com.pawnai.assistant.sensors.MarkKind
import com.pawnai.assistant.sensors.SensorPermissions
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudDialog
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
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
        HudText("Logs location, motion (still / walking / vehicle), steps, pressure and temperature on the phone. " +
                "The GPS is on only while you move. Parking marks work with logging off too: " +
                "\"ho parcheggiato qui\", \"dove ho parcheggiato?\", \"ricorda questo posto come palestra\".", color = Pawn.Muted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudText("Sensor recording", modifier = Modifier.weight(1f))
            HudToggle(checked = prefs.enabled, onChange = { v ->
                message = null
                if (v && !coarse) locationAsk.launch(SensorPermissions.foreground.toTypedArray())
                else scope.launch { message = runCatching { host.setEnabled(v) }.exceptionOrNull()?.message }
            })
        }
        (message ?: error)?.let { HudText(it, color = Pawn.Amber) }
        if (prefs.enabled) {
            HudText(listOfNotNull(
                    if (status.running) "running" else "not running",
                    status.motion.wire + if (status.gps) " · gps on" else " · gps off",
                    "${status.samples} samples today",
                    status.steps?.let { "step counter $it" },
                    status.pressureHpa?.let { "%.0f hPa".format(it) },
                    status.tempC?.let { "%.1f °C".format(it) },
                ).joinToString(" · "))
            if (status.running && status.locationOff) {
                HudText("The phone's location is switched off: nothing is logged until you turn it on.", color = Pawn.Amber)
            }
            status.lastFix?.let { f ->
                HudText("last fix ${time(f.ts)} · ±${f.accuracyM?.toInt() ?: "?"} m", color = Pawn.Muted, style = HudType.small)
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
                HudText("Detect parking automatically (beta)")
                HudText("After a drive of 3+ minutes followed by a minute of walking, the spot is saved. " +
                        "Getting off a bus looks the same; a parking you mark yourself always wins.", color = Pawn.Muted, style = HudType.small)
            }
            HudToggle(checked = prefs.autoParking, enabled = prefs.enabled, onChange = { host.setAutoParking(it) })
        }

        SectionHeader("Pawn server")
        HudText("To share with pawn-server, turn on \"Movement\" (a summary every 15 minutes) and \"Parking & places\" " +
                "in Settings → Phone bridge. Nothing leaves the phone otherwise.", color = Pawn.Muted, style = HudType.small)

        SectionHeader("Retention")
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudText("Keep samples for", modifier = Modifier.weight(1f))
            for (d in listOf(30, 90, 365)) {
                HudChoice("$d d", prefs.retentionDays == d) { host.setRetentionDays(d) }
            }
        }
        HudButton("Delete all samples", color = Pawn.Fault, quiet = true) { clearing = true }

        SectionHeader("Marked places")
        if (marks.isEmpty()) HudText("None yet. Say \"ho parcheggiato qui\" or use \"Mark parking\" in the notification.", color = Pawn.Muted)
        for (m in marks) {
            Column(Modifier.fillMaxWidth()) {
                HudText((if (m.kind == MarkKind.PARKING) "parking" + (if (m.auto) " (detected)" else "") else (m.label ?: "place")) + " · " + time(m.ts))
                HudText(listOfNotNull(m.address, "%.5f, %.5f".format(Locale.ROOT, m.lat, m.lon), m.accuracyM?.let { "±${it.toInt()} m" }).joinToString(" · "), color = Pawn.Muted, style = HudType.small)
                Row {
                    HudButton("Open map", quiet = true) {
                        val geo = Uri.parse("geo:${m.lat},${m.lon}?q=${m.lat},${m.lon}(${Uri.encode(m.label ?: "Parking")})")
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geo)) }
                            .onFailure { message = "No map app to open it." }
                    }
                    HudButton("Delete", color = Pawn.Muted, quiet = true) { deleting = m }
                }
            }
        }
    }

    deleting?.let { m ->
        HudDialog("Delete this mark?", onDismiss = { deleting = null }, confirm = "Delete", onConfirm = { scope.launch(Dispatchers.IO) { host.deleteMark(m.id) }; deleting = null }, danger = true) {
            HudText(m.address ?: m.label ?: "This place will be forgotten.")
        }
    }
    if (clearing) HudDialog("Delete all samples?", onDismiss = { clearing = false }, confirm = "Delete", onConfirm = { scope.launch(Dispatchers.IO) { host.store.clearSamples() }; clearing = false }, danger = true) {
            HudText("The location and sensor log on this phone is erased. Marked places are kept.")
        }
}

@Composable
private fun PermissionLine(title: String, granted: Boolean, hint: String?, onGrant: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            HudText(title)
            if (!granted && hint != null) HudText(hint, color = Pawn.Amber, style = HudType.small)
        }
        if (granted) HudIcon(HudIcons.Check, "allowed", tint = Pawn.Speak) else HudButton("Allow", quiet = true, onClick = onGrant)
    }
}

private fun time(ts: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts))
