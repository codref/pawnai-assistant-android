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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Offset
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
 * Full access as a top-bar toggle, drawn as a neon padlock in the HUD style:
 * - locked: a closed cyan lock, `SECURE` (tap to verify with fingerprint / screen lock);
 * - waiting: an amber lock with a scan line sweeping the body, `AUTH…` blinking (tap to bring the prompt back);
 * - unlocked: an open hot-pink lock that glitches now and then, `OPEN·12M` counting the idle minutes left
 *   (tap to lock again).
 */
@Composable
fun AccessButton(app: PawnApp) {
    val access by app.access.state.collectAsState()
    // Re-read the clock every few seconds so the minutes count down and expiry shows.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(access) {
        while (access is AccessState.Unlocked) { now = System.currentTimeMillis(); app.access.unlocked; kotlinx.coroutines.delay(5_000) }
    }
    // Only the states that move run the transition; off-page ([LocalMotion]) nothing does.
    val moving = LocalMotion.current && access != AccessState.Locked
    val scan: Float
    val glitch: Float
    if (moving) {
        val fx = rememberInfiniteTransition(label = "access-fx")
        scan = fx.animateFloat(0f, 1f, infiniteRepeatable(tween(1100)), label = "scan").value
        // Mostly steady, with a short stutter every couple of seconds: the glitch.
        glitch = fx.animateFloat(
            0f, 0f,
            infiniteRepeatable(androidx.compose.animation.core.keyframes {
                durationMillis = 2400
                0f at 0; 0f at 2000; 1f at 2040; -1f at 2090; 0.6f at 2140; 0f at 2200
            }),
            label = "glitch",
        ).value
    } else { scan = 0f; glitch = 0f }
    val blink = rememberBlink(800)
    val (color, tag) = when (val a = access) {
        is AccessState.Unlocked -> Pawn.Fault to "OPEN·${((a.untilMillis - now) / 60_000 + 1).coerceAtLeast(0)}M"
        AccessState.Pending -> Pawn.Amber to "AUTH…"
        AccessState.Locked -> Pawn.Cyan to "SECURE"
    }
    val open = access is AccessState.Unlocked
    val pending = access == AccessState.Pending
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable {
            if (open) app.access.lock() else app.access.requestUnlock()
        }.padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(width = 22.dp, height = 24.dp)) {
            val jitter = if (open) glitch * 2.dp.toPx() else 0f
            drawNeonLock(color, open, if (pending) scan else null, jitter)
            if (open && glitch != 0f) {
                // Chromatic split while it glitches: a cyan ghost offset the other way.
                drawNeonLock(Pawn.Cyan.copy(alpha = 0.45f), open = true, scan = null, dx = -jitter * 1.5f, glow = false)
            }
        }
        Text(
            tag,
            color = color.copy(alpha = if (pending) blink.coerceAtLeast(0.4f) else 1f),
            fontFamily = PawnMono, fontSize = 9.sp, letterSpacing = 1.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * A padlock in neon strokes: a cut-corner body with a keyhole, the shackle closed or swung open to the
 * left. Glow is the same strokes drawn wider and fainter underneath. [scan] (0..1) sweeps a line down the
 * body; [dx] shifts the whole lock sideways (the glitch).
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNeonLock(
    color: Color, open: Boolean, scan: Float?, dx: Float = 0f, glow: Boolean = true,
) {
    val w = size.width
    val h = size.height
    val line = 1.6.dp.toPx()
    val cut = 3.dp.toPx()
    val bodyTop = h * 0.45f
    val body = androidx.compose.ui.graphics.Path().apply {
        moveTo(dx + 0f, bodyTop)
        lineTo(dx + w - cut, bodyTop)
        lineTo(dx + w, bodyTop + cut)
        lineTo(dx + w, h)
        lineTo(dx + cut, h)
        lineTo(dx + 0f, h - cut)
        close()
    }
    // Shackle: a squared arch over the body; when open it lifts and slides left, one leg out of the body.
    val sw = w * 0.56f
    val left = (w - sw) / 2 + dx - if (open) w * 0.22f else 0f
    val lift = if (open) h * 0.12f else 0f
    val top = h * 0.06f - lift
    val bottom = bodyTop - if (open) lift + h * 0.04f else 0f
    val r = sw / 2
    val shackle = androidx.compose.ui.graphics.Path().apply {
        moveTo(left, bottom)
        lineTo(left, top + r)
        arcTo(androidx.compose.ui.geometry.Rect(left, top, left + sw, top + sw), 180f, 180f, false)
        lineTo(left + sw, if (open) top + r + h * 0.08f else bottom)
    }
    val passes = if (glow) listOf(5f to 0.12f, 3f to 0.25f, 1f to 1f) else listOf(1f to 1f)
    for ((k, a) in passes) {
        val st = androidx.compose.ui.graphics.drawscope.Stroke(width = line * k, cap = androidx.compose.ui.graphics.StrokeCap.Square)
        drawPath(shackle, color.copy(alpha = color.alpha * a), style = st)
        drawPath(body, color.copy(alpha = color.alpha * a), style = st)
    }
    drawPath(body, color.copy(alpha = color.alpha * if (open) 0.22f else 0.10f))
    // Keyhole: a dot and a slot.
    val cx = w / 2 + dx
    val cy = bodyTop + (h - bodyTop) * 0.42f
    drawCircle(color, radius = 1.6.dp.toPx(), center = Offset(cx, cy))
    drawLine(color, Offset(cx, cy), Offset(cx, cy + (h - bodyTop) * 0.32f), strokeWidth = 1.2.dp.toPx())
    if (scan != null) {
        val y = bodyTop + (h - bodyTop) * scan
        drawLine(color, Offset(dx + line, y), Offset(dx + w - line, y), strokeWidth = 1.dp.toPx())
        drawLine(color.copy(alpha = 0.3f), Offset(dx + line, y), Offset(dx + w - line, y), strokeWidth = 4.dp.toPx())
    }
}

/** Coloured dot + one line for pawn-server, re-probed every [POLL_MS] while the console is visible. */
@Composable
fun ServerStatusLine(app: PawnApp, onServerSettings: () -> Unit) {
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
        is ServerStatus.Online -> Pawn.Speak to "online · ${latency(s.millis)}"
        is ServerStatus.Unauthorized -> Pawn.Amber to "server reachable · token refused (${s.code})"
        is ServerStatus.Offline -> Pawn.Fault to "server offline · ${s.reason.take(40)}"
    }
    val busy = checking || status == ServerStatus.Checking
    val pulse = if (busy && LocalMotion.current) rememberInfiniteTransition(label = "server-pulse")
        .animateFloat(1f, 0.25f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "alpha").value else 1f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable {
            when (status) {
                ServerStatus.Unconfigured, is ServerStatus.Unauthorized -> onServerSettings()
                else -> scope.launch { health.check() }
            }
        },
    ) {
        StatusDot(color, Modifier.alpha(pulse))
        Spacer(Modifier.width(6.dp))
        Text(label, color = color, fontFamily = PawnMono, fontSize = 11.sp)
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

/** Short tag for the kind of output: BT, USB, WIRED, LE, PHONE. */
private fun kindTag(h: com.pawnai.assistant.audio.Headset?): String = when (h?.kind) {
    null -> "PHONE"
    com.pawnai.assistant.audio.Headset.Kind.WIRED -> "WIRED"
    com.pawnai.assistant.audio.Headset.Kind.USB -> "USB"
    com.pawnai.assistant.audio.Headset.Kind.BLUETOOTH -> "BT"
    com.pawnai.assistant.audio.Headset.Kind.LE_AUDIO -> "LE"
}

/**
 * Where Pawn talks and listens, as a compact top-bar button: the route icon over the kind of output in
 * use (Auto shows what it resolves to). Tap for the menu: Auto, Phone, each connected headset, and the
 * audio settings. A change during a session applies from the next one.
 */
@Composable
fun RouteButton(app: PawnApp, onAudioSettings: () -> Unit) {
    val routes = app.audioRoutes
    val choice by routes.choice.collectAsState()
    val connected by routes.connected.collectAsState()
    val headset by routes.headset.collectAsState()
    val mode by app.sessionPrefs.mode.collectAsState()
    val info by app.session.info.collectAsState()
    var open by remember { androidx.compose.runtime.mutableStateOf(false) }
    val choices = remember(choice, connected) { routes.choices() }
    val current = choices.firstOrNull { it.id == choice } ?: choices.first()
    val missing = routes.choiceMissing
    val icon = if (current.id == com.pawnai.assistant.audio.RouteChoice.AUTO) {
        if (headset != null) "🎧" else "🔊"
    } else routeIcon(current)
    val tag = when (current.id) {
        com.pawnai.assistant.audio.RouteChoice.AUTO -> "AUTO·" + kindTag(headset)
        com.pawnai.assistant.audio.RouteChoice.PHONE -> "PHONE"
        else -> if (missing) "AWAY" else kindTag(current.headset)
    }
    val color = if (missing) Pawn.Amber else Pawn.Cyan
    androidx.compose.foundation.layout.Box {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.clickable { open = true }.padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Text(icon + if (missing) "⚠" else "", fontSize = 20.sp, color = color)
            Text(tag, color = color, fontFamily = PawnMono, fontSize = 9.sp, letterSpacing = 1.sp)
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val now = info?.let { (if (it.conversation) "conversation" else "speaker") + " · " + it.route }
                ?: (headset?.let { "headset: ${it.label}" } ?: "no headset") + " → " +
                    if (app.audioRoutes.conversational(mode)) "conversation" else "speaker session"
            androidx.compose.material3.DropdownMenuItem(
                text = { Text(now, color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp) },
                onClick = {}, enabled = false,
            )
            choices.forEach { c ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text((if (c.id == choice) "● " else "○ ") + routeIcon(c) + " " + c.label, fontSize = 13.sp) },
                    onClick = { routes.choose(c.id); open = false },
                )
            }
            if (connected.isEmpty()) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("No headset connected.", color = Pawn.Muted, fontSize = 12.sp) }, onClick = {}, enabled = false)
            }
            if (info != null) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("Applies from the next session.", color = Pawn.Muted, fontSize = 12.sp) }, onClick = {}, enabled = false)
            }
            androidx.compose.material3.DropdownMenuItem(
                text = { Text("Audio settings ›", color = Pawn.Cyan, fontSize = 13.sp) },
                onClick = { open = false; onAudioSettings() },
            )
        }
    }
}

/** A latency in at most three digits: "850 ms", "1.2 s", "12 s". */
internal fun latency(ms: Long): String = when {
    ms < 1000 -> "$ms ms"
    ms < 9_950 -> "%.1f s".format(java.util.Locale.ROOT, ms / 1000.0)
    else -> "${(ms + 500) / 1000} s"
}
