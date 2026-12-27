package com.pawnai.assistant.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.audio.PeakMeter
import com.pawnai.assistant.ui.hud.HudSmallShape
import com.pawnai.assistant.ui.hud.LocalMotion
import com.pawnai.assistant.ui.hud.Pawn
import kotlin.math.log10

/**
 * Live waveform of what a microphone tap hears: mirrored bars of the input envelope scrolling
 * right-to-left (a port of the Linux HUD's `RecWaveform`). While [live] it redraws on every display frame
 * (draw phase only, no recomposition) and slides between peaks, so the newest bar glides in from the
 * right instead of the strip jumping 40 ms at a time. Frame callbacks stop when the app is not visible.
 */
@Composable
fun Waveform(
    meter: PeakMeter,
    color: Color,
    modifier: Modifier = Modifier,
    seconds: Int = 6,
    height: Dp = 40.dp,
    live: Boolean = true,
) {
    var frame by remember { mutableLongStateOf(0L) }
    if (live && LocalMotion.current) LaunchedEffect(meter) { while (true) withFrameNanos { frame = it } }
    val bars = seconds * PEAKS_PER_SEC
    val buf = remember(bars) { FloatArray(bars + 1) }
    Canvas(
        modifier.fillMaxWidth().height(height)
            .background(Pawn.Well, HudSmallShape)
            .border(1.dp, color.copy(alpha = 0.25f), HudSmallShape),
    ) {
        @Suppress("UNUSED_EXPRESSION") frame // read in the draw phase: redraw on every frame while live
        meter.copyLast(buf)
        val last = meter.lastPushNanos
        val frac = if (!live || last == 0L) 1f else ((System.nanoTime() - last) / FRAME_NANOS).toFloat().coerceIn(0f, 1f)
        val mid = size.height / 2
        val step = size.width / bars
        val bw = (step * 0.6f).coerceAtLeast(1f)
        drawLine(color.copy(alpha = 0.22f), Offset(0f, mid), Offset(size.width, mid), strokeWidth = 1f)
        val usable = size.height - 4f
        clipRect {
            for (i in buf.indices) {
                val v = buf[i]
                if (v < 0f) continue
                // i = bars is the newest peak: it enters from the right edge as frac goes 0 → 1.
                val x = size.width - (bars - i + frac) * step
                if (x < -step) continue
                val h = (barHeight(v) * usable).coerceAtLeast(1f)
                val age = ((bars - i) + frac) / bars // 0 newest .. 1 oldest
                drawRect(
                    if (v >= 0.98f) Pawn.Amber else color,
                    topLeft = Offset(x + (step - bw) / 2, mid - h / 2),
                    size = Size(bw, h),
                    alpha = (0.35f + 0.65f * (1f - age)).coerceIn(0.2f, 1f),
                )
            }
        }
    }
}

private const val FRAME_NANOS = 40_000_000.0

/** Linear peak → 0..1 on a -60..0 dBFS scale (speech stays visible). */
internal fun barHeight(p: Float): Float =
    if (p <= 0f) 0f else ((20f * log10(p) + 60f) / 60f).coerceIn(0f, 1f)

const val PEAKS_PER_SEC = 25
