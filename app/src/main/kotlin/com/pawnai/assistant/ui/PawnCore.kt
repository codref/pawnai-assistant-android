package com.pawnai.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.session.CoreCue
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.hud.LocalMotion
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.glitch
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

fun statusLine(session: SessionState): String = when (session) {
    SessionState.Idle -> "idle"
    is SessionState.Listening -> if (session.telling) (if (session.hearing) "go on, i'm listening…" else "take your time…") else (if (session.followUp) "follow-up · " else "") + if (session.hearing) "hearing…" else "listening…"
    is SessionState.Thinking -> "thinking…"
    is SessionState.Speaking -> "speaking · talk to interrupt"
    SessionState.Paused -> "paused · on a call"
}

/**
 * The presence core: a port of the desktop PresenceOrb (pawnai-assistant/ui PresenceOrb.vue). Drawn in the
 * same 400×400 space: halo, tick and arc rings, crosshair, outer/main rings that follow the mic [level],
 * listen and speak rings, the core disc and the pawn at the centre, plus one-shot cues (listen beep,
 * barge-in glitch, gesture ack).
 *
 * Idle and paused breathe slowly (main ring, core disc and halo swell on a 3.6 s cycle). Below ~120 dp only the rings, the core and the pawn are drawn.
 * With [onGesture] the core takes taps, long press and swipes, each confirmed by a haptic and a ripple.
 */
@Composable
fun PawnCore(
    modifier: Modifier,
    session: SessionState,
    /** Mic loudness 0..1, read in the draw phase only: the level ticks redraw the core, never recompose it. */
    level: () -> Float = { 0f },
    cues: Flow<CoreCue>? = null,
    onGesture: ((CoreGesture) -> Unit)? = null,
    /** False on a pager page: horizontal drags go to the pager, the core only takes vertical swipes. */
    sideSwipes: Boolean = true,
) {
    val target = when (session) {
        SessionState.Idle -> Pawn.Cyan
        is SessionState.Listening -> if (session.telling) Pawn.Speak else if (session.hearing) Pawn.Amber else Pawn.Cyan
        is SessionState.Thinking -> Pawn.Think
        is SessionState.Speaking -> Pawn.Speak
        SessionState.Paused -> Pawn.CyanDim
    }
    val color by animateColorAsState(target, tween(220), label = "core-color")
    val currentLevel by rememberUpdatedState(level)
    val lvl = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { currentLevel() }.collectLatest { lvl.animateTo(it, tween(90, easing = LinearEasing)) }
    }
    val stirTarget = when (session) {
        is SessionState.Listening -> if (session.hearing) 0.8f else 0.5f
        is SessionState.Thinking, is SessionState.Speaking -> 0.4f
        else -> 0f
    }
    val stir by animateFloatAsState(stirTarget, tween(160), label = "core-stir")

    // One clock for every continuous motion (idle breathing included). Compose stops the frames while
    // the screen is off or the app is in the background, and [LocalMotion] holds it while off-page.
    val motion = LocalMotion.current
    val time by produceState(0f, motion) {
        if (!motion) return@produceState
        val start = withFrameNanos { it } - (value * 1e9f).toLong()
        while (true) withFrameNanos { value = (it - start) / 1e9f }
    }

    val beep = remember { Animatable(1f) }
    val glitch = remember { Animatable(1f) }
    val ack = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(cues) {
        cues?.collect { c ->
            launch {
                when (c) {
                    CoreCue.LISTEN -> { beep.snapTo(0f); beep.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
                    CoreCue.BARGE -> { glitch.snapTo(0f); glitch.animateTo(1f, tween(200, easing = LinearEasing)) }
                }
            }
        }
    }
    val haptic = LocalHapticFeedback.current
    val gestures = if (onGesture == null) Modifier else Modifier.coreGestures(sideSwipes) { g ->
        haptic.performHapticFeedback(if (g == CoreGesture.LONG_PRESS) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
        scope.launch { ack.snapTo(0f); ack.animateTo(1f, tween(320, easing = FastOutSlowInEasing)) }
        onGesture(g)
    }

    val pawn = remember { pawnPath() }
    Canvas(modifier.then(gestures).semantics { contentDescription = "Pawn, ${statusLine(session)}" }) {
        val full = size.minDimension >= 120.dp.toPx()
        // Virtual units visible from the centre: the whole orb when big, the rings only when compact.
        val extent = if (full) 200f else 122f
        val k = size.minDimension / 2 / extent
        translate(size.width / 2 - 200f * k, size.height / 2 - 200f * k) {
            scale(k, k, pivot = Offset.Zero) {
                drawOrb(session, color, lvl.value, stir, time, full, pawn, beep.value, glitch.value, ack.value, k)
            }
        }
    }
}

private val C = Offset(200f, 200f)

/** Triangle wave 0..1..0 with [period] seconds per full cycle, eased like CSS ease-in-out alternate. */
private fun wave(t: Float, period: Float): Float {
    val x = (t % period) / period
    val tri = if (x < 0.5f) x * 2 else 2 - x * 2
    return (0.5f - 0.5f * cos(tri * PI)).toFloat()
}

private fun spin(t: Float, period: Float): Float = (t % period) / period * 360f

private fun DrawScope.drawOrb(
    s: SessionState, c: Color, level: Float, stir: Float, t: Float, full: Boolean, pawn: Path,
    beep: Float, glitch: Float, ack: Float, k: Float,
) {
    // Strokes are given in screen pixels / k so compact cores keep readable lines.
    val px = 1f / k
    val thinking = s is SessionState.Thinking
    val moving = s != SessionState.Idle && s != SessionState.Paused
    // Idle / paused breathing, 0..1 on a 3.6 s cycle (paused slower and fainter).
    val breath = when (s) {
        SessionState.Idle -> wave(t, 3.6f)
        SessionState.Paused -> 0.5f * wave(t, 6f)
        else -> 0f
    }
    if (full) {
        val haloA = (0.45f + 0.4f * stir + 0.3f * level + 0.35f * breath).coerceAtMost(1f)
        drawCircle(
            Brush.radialGradient(
                0f to c.copy(alpha = 0.28f * haloA), 0.55f to c.copy(alpha = 0.07f * haloA), 1f to Color.Transparent,
                center = C, radius = 190f,
            ),
            radius = 190f, center = C,
        )
        rotate(if (thinking) -spin(t, 40f) else 0f, C) {
            drawCircle(c.copy(alpha = 0.28f), 168f, C, style = Stroke(6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.2f, 10.5f))))
        }
        rotate(if (moving) spin(t, if (thinking) 6f else 24f) else 0f, C) {
            drawCircle(c.copy(alpha = 0.35f), 150f, C, style = Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(90f, 60f, 20f, 60f, 140f, 573f))))
        }
        val cross = c.copy(alpha = 0.35f)
        drawLine(cross, Offset(200f, 8f), Offset(200f, 26f), 1.5f)
        drawLine(cross, Offset(200f, 374f), Offset(200f, 392f), 1.5f)
        drawLine(cross, Offset(8f, 200f), Offset(26f, 200f), 1.5f)
        drawLine(cross, Offset(374f, 200f), Offset(392f, 200f), 1.5f)
    }
    drawCircle(c.copy(alpha = 0.2f), 100f * (1 + 0.12f * level), C, style = Stroke(maxOf(1f, 1.5f * px)))
    drawCircle(
        c.copy(alpha = (0.35f + 0.45f * stir + 0.4f * breath).coerceAtMost(1f)),
        82f * (1 + 0.08f * stir + 0.12f * level + 0.1f * breath - 0.04f), C, style = Stroke(maxOf(2f, 2f * px)),
    )
    if (s is SessionState.Listening) {
        drawCircle(Pawn.Cyan.copy(alpha = if (s.hearing) 0.75f else 0.55f), 82f * (1.05f + 0.35f * level), C, style = Stroke(maxOf(3f, 2.5f * px)))
    }
    if (s is SessionState.Speaking) {
        val w = wave(t, 1.38f)
        drawCircle(Pawn.Speak.copy(alpha = 0.35f + 0.4f * w), 88f * (1.08f + 0.12f * w), C, style = Stroke(maxOf(3f, 2.5f * px)))
    }
    // Core disc.
    drawCircle(c.copy(alpha = 0.18f + 0.5f * stir + 0.2f * breath), 36f * (1 + 0.08f * stir + 0.12f * level + 0.12f * breath - 0.05f), C)
    // One-shot cues.
    if (beep < 1f) drawCircle(Pawn.Hot.copy(alpha = 0.95f * (1 - beep)), 82f * (1 + 0.6f * beep), C, style = Stroke(4f))
    if (ack < 1f) drawCircle(c.copy(alpha = 0.8f * (1 - ack)), 40f + 70f * ack, C, style = Stroke(maxOf(3f, 2f * px)))
    // The pawn.
    val glyphA = if (thinking) 0.9f else 0.7f + 0.3f * stir + 0.1f * breath
    rotate(if (thinking) spin(t, 5.65f) else 0f, C) {
        drawPath(pawn, c.copy(alpha = glyphA))
    }
    if (glitch < 1f) {
        // Four steps over 200 ms: the pawn splits red/cyan and jitters.
        val step = (glitch * 4).toInt()
        val dx = floatArrayOf(-6f, 5f, -6f, 0f)[step.coerceIn(0, 3)]
        translate(dx, 0f) { drawPath(pawn, Pawn.Fault.copy(alpha = 0.8f)) }
        translate(-dx, 0f) { drawPath(pawn, Pawn.Cyan.copy(alpha = 0.8f)) }
    }
}

/**
 * A faceted (low-poly) pawn ~42 units tall centred on (200, 200), well inside the core disc (r36):
 * hexagon head, tapered collar, angular body and a sloped base, separated by thin gaps.
 * Designed on a 48-unit grid (centre 24, 22) and scaled up.
 */
private fun pawnPath(): Path {
    val s = 1.15f
    fun x(v: Float) = 200f + (v - 24f) * s
    fun y(v: Float) = 200f + (v - 22f) * s
    fun Path.poly(vararg p: Float) {
        moveTo(x(p[0]), y(p[1]))
        for (i in 2 until p.size step 2) lineTo(x(p[i]), y(p[i + 1]))
        close()
    }
    return Path().apply {
        poly(24f, 3.5f, 29.6f, 6.75f, 29.6f, 13.25f, 24f, 16.5f, 18.4f, 13.25f, 18.4f, 6.75f) // head
        poly(16f, 18f, 32f, 18f, 30f, 20.5f, 18f, 20.5f) // collar
        poly(20f, 22f, 28f, 22f, 29.5f, 28f, 33f, 34.5f, 15f, 34.5f, 18.5f, 28f) // body
        poly(12f, 36f, 36f, 36f, 38f, 40.5f, 10f, 40.5f) // base
    }
}
