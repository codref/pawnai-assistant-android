package com.pawnai.assistant.ui.hud

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Text in one of the [HudType] styles. */
@Composable
fun HudText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = Pawn.Text,
    style: TextStyle = HudType.body,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
    textAlign: TextAlign = TextAlign.Unspecified,
    softWrap: Boolean = true,
) = BasicText(text, modifier, style.copy(color = color, textAlign = textAlign), overflow = overflow, softWrap = softWrap, maxLines = maxLines)

@Composable
fun HudText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Pawn.Text,
    style: TextStyle = HudType.body,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
    textAlign: TextAlign = TextAlign.Unspecified,
    softWrap: Boolean = true,
) = BasicText(text, modifier, style.copy(color = color, textAlign = textAlign), overflow = overflow, softWrap = softWrap, maxLines = maxLines)

/** Spaced-out uppercase label. */
@Composable
fun HudLabel(text: String, modifier: Modifier = Modifier, color: Color = Pawn.Muted, style: TextStyle = HudType.label) =
    HudText(text.uppercase(), modifier, color, style, maxLines = 1)

/** The heading of a group on a page. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) = HudText("// " + text.uppercase(), modifier.semantics { heading() }, Pawn.CyanDim.copy(red = 0.25f, green = 0.62f, blue = 0.7f), HudType.label)

/**
 * A title in the display face with a soft neon bloom. It tears for a third of a second when it appears or
 * changes: slices of the text jump sideways, with a hot ghost behind.
 */
@Composable
fun NeonTitle(text: String, modifier: Modifier = Modifier, style: TextStyle = HudType.title, color: Color = Pawn.Cyan, maxLines: Int = 1, textAlign: TextAlign = TextAlign.Unspecified) {
    val motion = LocalMotion.current
    val t = remember { Animatable(1f) }
    LaunchedEffect(text) { if (motion) { t.snapTo(0f); t.animateTo(1f, tween(340, easing = LinearEasing)) } }
    val glow = remember(style, color) { style.copy(shadow = Shadow(color.copy(alpha = 0.75f), blurRadius = 16f)) }
    HudText(text, modifier.semantics { heading() }.glitch(t::value), color, glow, maxLines, textAlign = textAlign)
}

/** Horizontal tearing driven by [progress] 0..1; at 1 it draws the content untouched. */
fun Modifier.glitch(progress: () -> Float): Modifier = drawWithContent {
    val p = progress()
    if (p >= 1f) { drawContent(); return@drawWithContent }
    val step = (p * 9).toInt()
    val amp = (1f - p) * 9.dp.toPx()
    val slices = 5
    val h = size.height / slices
    for (i in 0 until slices) {
        // The same step always tears the same way: a cheap hash, not a random per frame.
        val r = ((i * 7919 + step * 104729) % 17) / 8.5f - 1f
        clipRect(-amp, i * h, size.width + amp, (i + 1) * h) {
            translate(r * amp) { this@drawWithContent.drawContent() }
        }
    }
    if (step % 3 == 0) drawRect(Pawn.Fault.copy(alpha = 0.35f * (1 - p)), Offset(0f, h * (step % slices)), Size(size.width, 2.dp.toPx()))
}
