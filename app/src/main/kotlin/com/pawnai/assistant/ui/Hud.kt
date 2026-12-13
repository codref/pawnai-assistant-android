package com.pawnai.assistant.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The HUD's cut-corner shape (top-right and bottom-left clipped, like the Linux panels). */
val HudShape = CutCornerShape(topEnd = 12.dp, bottomStart = 12.dp)
val HudSmallShape = CutCornerShape(topEnd = 6.dp, bottomStart = 6.dp)
/** For dots and cells under ~12 dp: the bigger cuts would eat the whole box. */
val HudTinyShape = CutCornerShape(topEnd = 2.dp, bottomStart = 2.dp)

/**
 * A HUD panel: dark glass, a 1 dp neon outline in [accent], a thicker accent rule on the left and faint
 * scanlines. The scanlines are one cached path (rebuilt only on resize), so the card costs nothing per frame.
 */
@Composable
fun HudCard(
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth()
            .background(Pawn.Panel, HudShape)
            .border(1.dp, accent.copy(alpha = 0.75f), HudShape)
            .neonGlow(accent.copy(alpha = 0.5f), HudShape, 4.dp)
            .drawWithCache {
                val lines = Path()
                val step = 3.dp.toPx()
                var y = 0f
                while (y < size.height) { lines.moveTo(0f, y); lines.lineTo(size.width, y); y += step }
                val rule = 2.dp.toPx()
                val inset = 12.dp.toPx()
                onDrawBehind {
                    drawPath(lines, Color.White.copy(alpha = 0.025f), style = Stroke(width = 1f))
                    drawLine(accent, Offset(rule / 2, inset), Offset(rule / 2, size.height - inset), strokeWidth = rule)
                }
            }
            .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        content = content,
    )
}

/** Monospace, spaced-out uppercase label. */
@Composable
fun HudLabel(text: String, color: Color = Pawn.Muted, size: TextUnit = 11.sp, modifier: Modifier = Modifier) {
    Text(text.uppercase(), color = color, fontFamily = PawnMono, fontSize = size, letterSpacing = 2.sp, modifier = modifier)
}

/** A cut-corner outlined HUD button. [danger] paints it in [Pawn.Fault]. */
@Composable
fun HudButton(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Pawn.Cyan,
    enabled: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val c = if (danger) Pawn.Fault else color
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .background(c.copy(alpha = 0.08f), HudSmallShape)
            .border(1.dp, c.copy(alpha = 0.8f), HudSmallShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(text.uppercase(), color = c, fontFamily = PawnMono, fontSize = 12.sp, letterSpacing = 1.sp)
    }
}

/** The neon switch used across the Console (hands-free, ambient). */
@Composable
fun HudToggle(checked: Boolean, onChange: (Boolean) -> Unit, on: Color = Pawn.Speak, enabled: Boolean = true) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Pawn.Void,
            checkedTrackColor = on,
            uncheckedThumbColor = Pawn.Muted,
            uncheckedTrackColor = Pawn.Panel,
            uncheckedBorderColor = Pawn.CyanDim,
        ),
    )
}

/** 0.25..1 alpha pulse for a "live" dot. */
@Composable
fun rememberBlink(periodMs: Int = 900): Float {
    if (!LocalMotion.current) return 1f
    val t = rememberInfiniteTransition(label = "blink")
    val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(periodMs / 2), RepeatMode.Reverse), label = "blink")
    return a
}

/** mm:ss, or h:mm:ss past an hour. */
fun hudClock(seconds: Double): String {
    val t = seconds.toLong().coerceAtLeast(0)
    val h = t / 3600
    val m = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** A small tappable header chip: `● REC`, `AMB`. */
@Composable
fun HudChip(text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .background(if (filled) color.copy(alpha = 0.18f) else Color.Transparent, HudSmallShape)
            .border(1.dp, color, HudSmallShape)
            .let { if (filled) it.neonGlow(color, HudSmallShape, 4.dp) else it }
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, color = color, fontFamily = PawnMono, fontSize = 11.sp, letterSpacing = 1.sp)
    }
}

/** Full-width faint separator. */
@Composable
fun HudRule(color: Color = Pawn.CyanDim) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).background(color.copy(alpha = 0.35f)).padding(top = 1.dp))
}
