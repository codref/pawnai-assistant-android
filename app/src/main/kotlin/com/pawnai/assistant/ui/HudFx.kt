package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Neon bloom around [shape]: the outline stroked wide and faint, then narrower and brighter (no blur, so it
 * costs a few path draws and works on every API level).
 */
fun Modifier.neonGlow(color: Color, shape: Shape = RectangleShape, spread: Dp = 6.dp): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val s = spread.toPx()
    onDrawBehind {
        drawOutline(outline, color.copy(alpha = color.alpha * 0.07f), style = Stroke(s * 2))
        drawOutline(outline, color.copy(alpha = color.alpha * 0.12f), style = Stroke(s))
        drawOutline(outline, color.copy(alpha = color.alpha * 0.25f), style = Stroke(s / 2.5f))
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

/**
 * The terminal prompt line: `›` then the text, a cyan caret, a dim rule under it. Enter sends ([onSend]);
 * [trailing] holds the send / slash keys.
 */
@Composable
fun HudPrompt(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    focus: FocusRequester? = null,
    accent: Color = Pawn.Cyan,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth()
            .background(Pawn.Well, HudSmallShape)
            .border(1.dp, accent.copy(alpha = 0.55f), HudSmallShape)
            .neonGlow(accent.copy(alpha = 0.6f), HudSmallShape, 4.dp)
            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("›", color = accent, fontFamily = PawnMono, fontSize = 18.sp)
        Box(Modifier.width(8.dp))
        Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
            if (value.text.isEmpty()) Text(placeholder, color = Pawn.Muted.copy(alpha = 0.7f), fontFamily = PawnMono, fontSize = 14.sp)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().let { if (focus != null) it.focusRequester(focus) else it },
                textStyle = TextStyle(color = Pawn.Text, fontFamily = PawnMono, fontSize = 14.sp, lineHeight = 20.sp),
                cursorBrush = SolidColor(accent),
                maxLines = 6,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
            )
        }
        trailing()
    }
}

/** A square key for the prompt row: `/`, `▶`, `✕`. */
@Composable
fun HudKey(label: String, color: Color = Pawn.Cyan, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.padding(start = 4.dp)
            .border(1.dp, color.copy(alpha = if (enabled) 0.7f else 0.25f), HudTinyShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = color.copy(alpha = if (enabled) 1f else 0.35f), fontFamily = PawnMono, fontSize = 15.sp)
    }
}

/**
 * Page indicator for the pager: one segment per page, the lit bar sliding with the swipe ([position] =
 * current page + offset fraction, read at draw time so it never recomposes the pages).
 */
@Composable
fun HudTabStrip(labels: List<String>, position: () -> Float, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(26.dp)) {
        Row(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { i, l ->
                Box(
                    Modifier.weight(1f).height(24.dp).clickable { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) { Text(l.uppercase(), color = Pawn.Muted, fontFamily = PawnDisplay, fontSize = 10.sp, letterSpacing = 3.sp) }
            }
        }
        Box(
            Modifier.matchParentSize().drawBehind {
                val n = labels.size.coerceAtLeast(1)
                val seg = size.width / n
                val x = position().coerceIn(0f, (n - 1).toFloat()) * seg
                val y = size.height - 1.dp.toPx()
                drawLine(Pawn.CyanDim.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                val inset = seg * 0.18f
                drawLine(Pawn.Cyan.copy(alpha = 0.18f), Offset(x + inset, y), Offset(x + seg - inset, y), 6.dp.toPx())
                drawLine(Pawn.Cyan, Offset(x + inset, y), Offset(x + seg - inset, y), 2.dp.toPx())
            },
        )
    }
}

/** A title in the display face with a soft neon bloom (text shadow in its own colour). */
@Composable
fun NeonTitle(text: String, size: TextUnit = 22.sp, modifier: Modifier = Modifier, color: Color = Pawn.Cyan) {
    Text(
        text,
        modifier = modifier,
        maxLines = 1,
        softWrap = false,
        style = TextStyle(
            color = color, fontFamily = PawnDisplay, fontSize = size, letterSpacing = size * 0.3f,
            shadow = Shadow(color.copy(alpha = 0.8f), blurRadius = 14f),
        ),
    )
}
