package com.pawnai.assistant.ui.settings

import android.Manifest
import android.content.Intent
import android.text.format.DateUtils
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.bridge.BridgePermissions
import com.pawnai.assistant.bridge.BridgeWork
import com.pawnai.assistant.bridge.FlavorBridge
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.LiveTools
import com.pawnai.assistant.ui.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun EventKind.title() = when (this) {
    EventKind.CALL -> "Calls"
    EventKind.SMS -> "SMS"
    EventKind.NOTIFICATION -> "Notifications"
    EventKind.LOCATION -> "Location"
    EventKind.STATUS -> "Battery & network"
    EventKind.TRACE -> "Movement (sensor recording)"
    EventKind.PLACE -> "Parking & places"
}

private fun EventKind.describe() = when (this) {
    EventKind.CALL -> if (FlavorBridge.READS_PROVIDERS) "Call log: number, name, direction, duration." else "Missed-call notifications."
    EventKind.SMS -> if (FlavorBridge.READS_PROVIDERS) "Received and sent messages." else "Messages, as shown by the SMS app's notifications."
    EventKind.NOTIFICATION -> "Title and text of notifications from the apps you pick."
    EventKind.LOCATION -> "Coarse position (about 1 km) every 15 minutes."
    EventKind.STATUS -> "Battery level, charging, network type, ringer mode."
    EventKind.TRACE -> "Every 15 minutes: precise path, still / walking / vehicle time, distance, steps. Needs sensor recording on."
    EventKind.PLACE -> "Each parking spot and named place you mark (and detected parking)."
}

private fun toolTitle(tool: String) = when (tool) {
    LiveTools.LOCATION_NOW -> "Where am I now"
    LiveTools.STATUS_NOW -> "Battery & network now"
    LiveTools.NOTIFY -> "Show a notification"
    LiveTools.SMS_SEND -> "Send an SMS"
    LiveTools.SPEAK -> "Speak a message"
    LiveTools.TIMER_SET -> "Start a timer"
    LiveTools.MEDIA_PLAY -> "Play from your library"
    LiveTools.MEDIA_CONTROL -> "Control library playback"
    LiveTools.ACCESS_APPROVE -> "Approve other assistants"
    else -> tool
}

private fun toolDescribe(tool: String) = when (tool) {
    LiveTools.LOCATION_NOW -> "Pawn asks the phone for a fresh coarse position."
    LiveTools.STATUS_NOW -> "Pawn reads battery, charging, network and ringer."
    LiveTools.NOTIFY -> "Pawn can post a reminder or message on this phone."
    LiveTools.SMS_SEND -> "Every message is shown here first and needs your fingerprint or screen lock."
    LiveTools.SPEAK -> "Pawn can say a reminder aloud on this phone when you are near it."
    LiveTools.TIMER_SET -> "Pawn can start a countdown timer on this phone."
    LiveTools.MEDIA_PLAY -> "Pawn can play narrated articles and music from your library on this phone."
    LiveTools.MEDIA_CONTROL -> "Pawn can pause, skip, seek or stop what this phone is playing."
    LiveTools.ACCESS_APPROVE -> "\"Sblocca col telefono\" on the laptop asks here; you confirm with your fingerprint or screen lock."
    else -> ""
}

/**
 * Phone bridge: opt-in context for pawn-server. Everything starts off; each category asks for its
 * own permission when switched on. Turning a category off drops what is queued for it and tells the
 * server, which then deletes what it stored for that category.
 */
@Composable
fun PhoneBridgeSettingsScreen(app: PawnApp) {
    val context = LocalContext.current
    val bridge = app.bridge
    val state by app.bridgeSettings.state.collectAsState()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var resumed by remember { mutableIntStateOf(0) } // re-check permissions when coming back from system settings
    var pending by remember { mutableIntStateOf(0) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) { resumed++; bridge.apply() } }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(resumed, state) { pending = withContext(Dispatchers.IO) { bridge.outbox.count() } }

    var asking by remember { mutableStateOf<EventKind?>(null) }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumed++ }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val kind = asking ?: return@rememberLauncherForActivityResult
        asking = null
        if (result.values.all { it }) {
            bridge.setCategory(kind, true)
            if (kind == EventKind.LOCATION && !BridgePermissions.hasBackgroundLocation(context))
                background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            status = "${kind.title()}: permission denied, left off"
        }
    }

    var askingTool by remember { mutableStateOf<String?>(null) }
    val toolPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val tool = askingTool ?: return@rememberLauncherForActivityResult
        askingTool = null
        if (result.values.all { it }) bridge.setLiveTool(tool, true) else status = "${toolTitle(tool)}: permission denied, left off"
    }

    fun turnOnTool(tool: String) {
        val missing = bridge.tools.permissionsFor(tool).filter { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { askingTool = tool; toolPerms.launch(missing.toTypedArray()); return }
        bridge.setLiveTool(tool, true)
    }

    fun turnOn(kind: EventKind) {
        val missing = BridgePermissions.missingRuntime(context, kind)
        if (missing.isNotEmpty()) { asking = kind; runtime.launch(missing.toTypedArray()); return }
        bridge.setCategory(kind, true)
        if (BridgePermissions.needsListener(kind) && !com.pawnai.assistant.bridge.PawnNotificationListener.hasAccess(context))
            runCatching { context.startActivity(BridgePermissions.listenerSettingsIntent(context)) }
        if (kind == EventKind.LOCATION && !BridgePermissions.hasBackgroundLocation(context))
            background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    fun run(label: String, block: suspend () -> Result<Unit>) {
        busy = true; status = "$label…"
        scope.launch {
            status = block().fold({ "$label: done" }, { "$label failed: ${it.message}" })
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Shares what you pick with your pawn-server, so Pawn can remember it and answer about it " +
                "(\"who texted me today?\"). Nothing is sent until you register and switch on a category.",
            color = Pawn.Muted, fontSize = 13.sp,
        )

        SectionHeader("This phone")
        Text(
            when {
                state.registered -> "✓ registered · ${state.deviceId.take(8)}"
                !bridge.serverConfigured -> "Set the pawn-server URL first (Pawn server page)"
                !bridge.canRegister -> "Set the pawn-server token first (Pawn server page)"
                else -> "not registered"
            },
            color = if (state.registered) Pawn.Speak else Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp,
        )
        if (!state.registered) {
            OutlinedButton(enabled = bridge.canRegister && !busy, onClick = { run("Register") { bridge.register() } }) { Text("Register phone") }
        }

        ToggleRow(
            "Share with pawn-server",
            if (state.registered) "Master switch: off stops every collector and clears the queue." else "Register the phone first.",
            checked = state.enabled, enabled = state.registered,
        ) { bridge.setEnabled(it) }

        SectionHeader("What to share")
        EventKind.entries.forEach { kind ->
            val on = kind in state.categories
            val problem = remember(resumed, on) { if (on) BridgePermissions.problem(context, kind) else "" }
            ToggleRow(kind.title(), kind.describe(), checked = on, enabled = state.enabled, warning = problem) { want ->
                if (want) turnOn(kind) else bridge.setCategory(kind, false)
            }
            if (problem == "needs notification access") {
                TextButton(onClick = { runCatching { context.startActivity(BridgePermissions.listenerSettingsIntent(context)) } }) {
                    Text("Grant notification access")
                }
            }
            if (kind == EventKind.NOTIFICATION && on && state.enabled) AppPicker(state.notificationPackages) { app.bridgeSettings.setNotificationPackages(it) }
        }

        SectionHeader("Live tools")
        Text(
            "Lets Pawn ask this phone for something right now. pawn-server wakes the phone through " +
                "UnifiedPush: install the ntfy app and point it at your ntfy server.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        val distributor = remember(resumed, state.pushEndpoint) { bridge.distributor }
        val installed = remember(resumed) { bridge.distributorsInstalled }
        Text(
            when {
                state.pushEndpoint.isNotEmpty() -> "✓ push connected" + (distributor?.let { " · $it" } ?: "")
                !installed -> "no push distributor: install ntfy"
                state.pushError.isNotEmpty() -> state.pushError
                else -> "push not connected"
            },
            color = if (state.pushEndpoint.isNotEmpty()) Pawn.Speak else Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp,
        )
        if (state.pushEndpoint.isEmpty() && state.liveTools.isNotEmpty()) {
            OutlinedButton(enabled = installed, onClick = { if (bridge.connectPush()) status = "Connecting push…" }) { Text("Connect push") }
        }
        // MIUI and other battery savers kill the distributor's connection: wake-ups are then lost and
        // Pawn's commands only arrive when the app asks for them (after each answer from the server).
        val ctx = LocalContext.current
        val throttled = remember(resumed, distributor) {
            distributor?.let { pkg ->
                runCatching {
                    !ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(pkg)
                }.getOrDefault(false)
            } ?: false
        }
        if (state.pushEndpoint.isNotEmpty() && throttled) {
            Text(
                "⚠ battery optimisation is on for $distributor: the system may stop it and push wake-ups get lost. " +
                    "Set its battery use to \"No restrictions\".",
                color = Pawn.Amber, fontSize = 12.sp,
            )
            OutlinedButton(onClick = {
                ctx.startActivity(
                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$distributor"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }) { Text("Open $distributor settings") }
        }
        LiveTools.all.filter { bridge.tools.supported(it) }.forEach { tool ->
            val on = tool in state.liveTools
            val warn = remember(resumed, on) { if (on && !bridge.tools.permitted(tool)) "permission not granted" else "" }
            ToggleRow(toolTitle(tool), toolDescribe(tool), checked = on, enabled = state.enabled, warning = warn) { want ->
                if (want) turnOnTool(tool) else bridge.setLiveTool(tool, false)
            }
        }

        SectionHeader("Wake word")
        val link = app.link
        var shareClips by remember { mutableStateOf(link.shareWakeClips) }
        var serverModel by remember { mutableStateOf(link.useServerModel) }
        ToggleRow(
            "Share wake clips",
            "The 2 seconds that triggered each \"hey pawn\", labelled by what followed, go to pawn-server on Wi-Fi to improve the shared model. " +
                "${link.queuedClips} queued.",
            checked = shareClips, enabled = state.registered, warning = "",
        ) { want -> link.shareWakeClips = want; shareClips = want }
        ToggleRow(
            "Use pawn-server's wake model",
            "Download the model the laptop publishes (wake-train publish). Current: ${link.modelVersion ?: "bundled"}. Restart hands-free to load a new one.",
            checked = serverModel, enabled = state.registered, warning = "",
        ) { want -> link.useServerModel = want; serverModel = want }

        SectionHeader("Sync")
        Text(
            "Last sync: " + if (state.lastSyncMs == 0L) "never" else DateUtils.getRelativeTimeSpanString(state.lastSyncMs).toString() +
                " · $pending queued",
            color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp,
        )
        if (state.lastError.isNotEmpty()) Text("Last error: ${state.lastError}", color = Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
        OutlinedButton(enabled = state.enabled && state.registered, onClick = { BridgeWork.now(context); status = "Upload queued" }) { Text("Send now") }

        SectionHeader("Server data")
        Text("Deletes this phone and everything it sent from pawn-server, and switches sharing off.", color = Pawn.Muted, fontSize = 13.sp)
        OutlinedButton(enabled = state.registered && !busy, onClick = { confirmForget = true }) { Text("Forget server data") }

        if (status.isNotEmpty()) Text(status, color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
    }

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget server data?") },
            text = { Text("pawn-server deletes this phone's registration and every call, SMS, notification, location and status event it stored. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirmForget = false; run("Forget") { bridge.forget() } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ToggleRow(title: String, summary: String, checked: Boolean, enabled: Boolean = true, warning: String = "", onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) Pawn.Text else Pawn.Muted)
            Text(summary, color = Pawn.Muted, fontSize = 13.sp)
            if (warning.isNotEmpty()) Text(warning, color = Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Allow-list for notification sharing: launchable apps, checked = shared. Collapsed by default. */
@Composable
private fun AppPicker(selected: Set<String>, onChange: (Set<String>) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(open) {
        if (open && apps.isEmpty()) apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }
                .filter { it.first != context.packageName }
                .sortedBy { it.second.lowercase() }
        }
    }
    TextButton(onClick = { open = !open }) { Text((if (open) "▾ " else "▸ ") + "Apps to share (${selected.size})") }
    if (open) {
        if (apps.isEmpty()) Text("loading…", color = Pawn.Muted, fontSize = 12.sp)
        apps.forEach { (pkg, label) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = pkg in selected, onCheckedChange = { onChange(if (it) selected + pkg else selected - pkg) })
                Column(Modifier.weight(1f)) {
                    Text(label, color = Pawn.Text, fontSize = 14.sp)
                    Text(pkg, color = Pawn.Muted, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 11.sp)
                }
            }
        }
    }
}
