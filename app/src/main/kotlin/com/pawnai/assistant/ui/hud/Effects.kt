package com.pawnai.assistant.ui.hud

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Neon bloom around [shape]: the outline stroked wide and faint, then narrower and brighter (no blur, so it
 * costs a few path draws and works on every API level).
 */
fun Modifier.neonGlow(color: Color, shape: Shape = RectangleShape, spread: Dp = 6.dp): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val s = spread.toPx()
    val steps = (spread.value * 0.9f).toInt().coerceIn(3, 10)
    onDrawBehind {
        // Thin steps on a big glow, so it fades instead of showing its rings.
        for (i in steps downTo 1) drawOutline(outline, color.copy(alpha = color.alpha * 0.42f / steps * (1.35f - i / steps.toFloat() * 0.7f)), style = Stroke(s * 2 * i / steps))
    }
}

/** Faint CRT scanlines over the content; one cached path, rebuilt only on resize. */
fun Modifier.scanlines(alpha: Float = 0.035f, step: Dp = 3.dp): Modifier = drawWithCache {
    val lines = Path()
    val st = step.toPx()
    var y = 0f
    while (y < size.height) { lines.moveTo(0f, y); lines.lineTo(size.width, y); y += st }
    onDrawWithContent {
        drawContent()
        drawPath(lines, Color.White.copy(alpha = alpha), style = Stroke(width = 1f))
    }
}

/** Corner brackets instead of a full border: the targeting-reticle frame. */
fun Modifier.hudFrame(color: Color = Pawn.CyanDim, arm: Dp = 10.dp, width: Dp = 1.dp): Modifier = drawBehind {
    val a = arm.toPx()
    val w = width.toPx()
    val r = size.width
    val b = size.height
    fun l(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, Offset(x1, y1), Offset(x2, y2), w)
    l(0f, 0f, a, 0f); l(0f, 0f, 0f, a)
    l(r, 0f, r - a, 0f); l(r, 0f, r, a)
    l(0f, b, a, b); l(0f, b, 0f, b - a)
    l(r, b, r - a, b); l(r, b, r, b - a)
}

/** A bright line crosses the content once whenever [key] changes: something just switched. */
fun Modifier.neonSweep(key: Any?, color: Color = Pawn.Cyan): Modifier = composed {
    val motion = LocalMotion.current
    val t = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        if (motion) { t.snapTo(0f); t.animateTo(1f, tween(420, easing = FastOutSlowInEasing)) }
    }
    drawWithContent {
        drawContent()
        val p = t.value
        if (p < 1f) {
            val w = size.width * 0.3f
            val x = -w + (size.width + w) * p
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, color.copy(alpha = 0.35f * (1 - p)), Color.Transparent), x, x + w),
                Offset(x, 0f), Size(w, size.height),
            )
        }
    }
}

/** 0.25..1 alpha pulse for a "live" dot. */
@Composable
fun rememberBlink(periodMs: Int = 900): Float {
    if (!LocalMotion.current) return 1f
    val t = rememberInfiniteTransition(label = "blink")
    val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(periodMs / 2), RepeatMode.Reverse), label = "blink")
    return a
}

/** Behind a cover: its colour glowing from above, and a synthwave floor running to the horizon. */
fun Modifier.coverBackdrop(tint: Color): Modifier = drawWithCache {
    val glow = Brush.radialGradient(
        listOf(tint.copy(alpha = 0.38f), tint.copy(alpha = 0.10f), Color.Transparent),
        center = Offset(size.width / 2, size.height * 0.22f), radius = size.maxDimension * 0.62f,
    )
    val horizon = size.height * 0.72f
    val floor = Path()
    for (i in -9..9) {
        floor.moveTo(size.width / 2 + i * size.width * 0.035f, horizon)
        floor.lineTo(size.width / 2 + i * size.width * 0.24f, size.height)
    }
    var y = 0.02f
    while (y < 1f) { val yy = horizon + (size.height - horizon) * y; floor.moveTo(0f, yy); floor.lineTo(size.width, yy); y = y * 1.55f + 0.02f }
    val fade = Brush.verticalGradient(listOf(Color.Transparent, tint.copy(alpha = 0.16f)), horizon, size.height)
    onDrawBehind {
        drawRect(Pawn.Void)
        drawRect(glow)
        drawPath(floor, fade, style = Stroke(1.dp.toPx()))
    }
}

/**
 * Live audio bars, mirrored around the middle. [levels] fills the array with 0..1 per band and returns
 * false when there is nothing to show; bars fall slowly so quiet passages stay calm. Reads audio only while
 * it is on screen and [live].
 */
@Composable
fun Spectrum(levels: (FloatArray) -> Boolean, modifier: Modifier = Modifier, color: Color = Pawn.Cyan, bands: Int = 32, live: Boolean = true) {
    val raw = remember(bands) { FloatArray(bands) }
    val held = remember(bands) { FloatArray(bands) }
    var frame by remember { mutableLongStateOf(0L) }
    val motion = LocalMotion.current
    LaunchedEffect(live, motion) {
        if (!motion) { held.fill(0f); frame++; return@LaunchedEffect }
        var idle = 0
        while (live || idle < 40) withFrameNanos { now ->
            if (!live || !levels(raw)) { raw.fill(0f); idle++ } else idle = 0
            for (i in held.indices) held[i] = maxOf(raw[i], held[i] - 0.035f).coerceIn(0f, 1f)
            frame = now
        }
    }
    Canvas(modifier) {
        @Suppress("UNUSED_EXPRESSION") frame // read in the draw phase: redraw without recomposing
        val step = size.width / bands
        val w = (step * 0.62f).coerceAtLeast(1f)
        val floor = 2.dp.toPx()
        for (i in 0 until bands) {
            val h = floor + held[i] * (size.height - floor)
            val hot = held[i]
            drawRect(color.copy(alpha = 0.35f + 0.6f * hot), Offset(i * step + (step - w) / 2, (size.height - h) / 2), Size(w, h))
        }
    }
}
