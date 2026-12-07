package com.pawnai.assistant.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pawnai.assistant.settings.ServerStatus
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.access.AccessState

/**
 * Live session state for the console: where audio goes, the wake word, and the full-access countdown.
 * The choices behind these live in Settings; tapping a line opens the page that changes it.
 */
@Composable
fun SessionStatusRow(
    app: PawnApp,
    handsFree: Boolean,
    onAudio: () -> Unit,
    onHandsFree: () -> Unit,
    onServerSettings: () -> Unit,
) {
    val mode by app.sessionPrefs.mode.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    val info by app.session.info.collectAsState()
    val access by app.access.state.collectAsState()
    Column {
        ServerStatusLine(app, onServerSettings)
        val conversation = app.audioRoutes.conversational(mode)
        val line = info?.let { (if (it.conversation) "conversation" else "speaker") + " · " + it.route }
            ?: (headset?.let { "headset: ${it.label}" } ?: "no headset") + " → " + if (conversation) "conversation" else "speaker session"
        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            RouteChip(app, running = info != null)
            Text(
                " " + line, color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 2,
                modifier = Modifier.weight(1f).clickable(onClick = onAudio),
            )
        }
        Text(
            if (handsFree) "◉ listening for \"hey pawn\"" else "○ hands-free off",
            color = if (handsFree) Pawn.Speak else Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
            modifier = Modifier.clickable(onClick = onHandsFree),
        )
        when (val a = access) {
            is AccessState.Unlocked -> {
                // Re-read the clock every few seconds so the minutes count down and expiry shows.
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(a) { while (true) { now = System.currentTimeMillis(); app.access.unlocked; kotlinx.coroutines.delay(5_000) } }
                val min = ((a.untilMillis - now) / 60_000 + 1).coerceAtLeast(0)
                FilterChip(selected = true, onClick = { app.access.lock() }, label = { Text("full access · $min min · tap to lock", fontSize = 12.sp) })
            }
            AccessState.Pending -> Text("waiting for unlock on the phone…", color = Pawn.Amber, fontSize = 12.sp)
            AccessState.Locked -> {}
        }
    }
}

/** Coloured dot + one line for pawn-server, re-probed every [POLL_MS] while the console is visible. */
@Composable
private fun ServerStatusLine(app: PawnApp, onServerSettings: () -> Unit) {
    val health = app.serverHealth
    val status by health.status.collectAsState()
    val checking by health.checking.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { health.check(); kotlinx.coroutines.delay(POLL_MS) }
        }
    }
    val scope = rememberCoroutineScope()
    val (color, label) = when (val s = status) {
        ServerStatus.Unconfigured -> Pawn.Muted to "server not set · tap to configure"
        ServerStatus.Checking -> Pawn.Amber to "server · checking…"
        is ServerStatus.Online -> Pawn.Speak to "server online · ${s.millis} ms"
        is ServerStatus.Unauthorized -> Pawn.Amber to "server reachable · token refused (${s.code})"
        is ServerStatus.Offline -> Pawn.Fault to "server offline · ${s.reason.take(40)}"
    }
    val pulse = rememberInfiniteTransition(label = "server-pulse")
        .animateFloat(1f, 0.25f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "alpha")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable {
            when (status) {
                ServerStatus.Unconfigured, is ServerStatus.Unauthorized -> onServerSettings()
                else -> scope.launch { health.check() }
            }
        },
    ) {
        StatusDot(color, Modifier.alpha(if (checking || status == ServerStatus.Checking) pulse.value else 1f))
        Spacer(Modifier.width(6.dp))
        Text(label, color = color, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    }
}

@Composable
private fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(modifier.size(8.dp).background(color, CircleShape))
}

private const val POLL_MS = 30_000L

/** Icon for a route: 🔊 phone, 🎧 headset, ↺ auto. */
private fun routeIcon(c: com.pawnai.assistant.audio.RouteChoice): String = when {
    c.id == com.pawnai.assistant.audio.RouteChoice.AUTO -> "↺"
    c.id == com.pawnai.assistant.audio.RouteChoice.PHONE -> "🔊"
    else -> "🎧"
}

/**
 * Where Pawn talks and listens: a chip with the current pick; tap for the menu (Auto, Phone, each
 * connected headset). A change during a session applies from the next one.
 */
@Composable
fun RouteChip(app: PawnApp, running: Boolean) {
    val routes = app.audioRoutes
    val choice by routes.choice.collectAsState()
    val connected by routes.connected.collectAsState()
    var open by remember { androidx.compose.runtime.mutableStateOf(false) }
    val choices = remember(choice, connected) { routes.choices() }
    val current = choices.firstOrNull { it.id == choice } ?: choices.first()
    val missing = routes.choiceMissing
    androidx.compose.foundation.layout.Box {
        FilterChip(
            selected = choice != com.pawnai.assistant.audio.RouteChoice.AUTO,
            onClick = { open = true },
            label = {
                Text(
                    routeIcon(current) + " " + current.short + if (missing) " ⚠" else "",
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    color = if (missing) Pawn.Amber else Pawn.Text,
                )
            },
        )
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { c ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        androidx.compose.foundation.layout.Column {
                            Text((if (c.id == choice) "● " else "○ ") + routeIcon(c) + " " + c.label, fontSize = 13.sp)
                        }
                    },
                    onClick = { routes.choose(c.id); open = false },
                )
            }
            if (connected.isEmpty()) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("No headset connected.", color = Pawn.Muted, fontSize = 12.sp) }, onClick = {}, enabled = false)
            }
            if (running) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("Applies from the next session.", color = Pawn.Muted, fontSize = 12.sp) }, onClick = {}, enabled = false)
            }
        }
    }
}
