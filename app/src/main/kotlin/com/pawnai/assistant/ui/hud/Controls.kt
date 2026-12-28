package com.pawnai.assistant.ui.hud

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * A cut-corner button. [danger] paints it red, [filled] makes it the page's main action, [quiet] drops the
 * outline for the lesser ones. The touch area is 48 dp high whatever the drawing is.
 */
@Composable
fun HudButton(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Pawn.Cyan,
    enabled: Boolean = true,
    danger: Boolean = false,
    filled: Boolean = false,
    quiet: Boolean = false,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val c = if (danger) Pawn.Fault else color
    val ink = if (filled) Pawn.Void else c
    Box(
        modifier.heightIn(min = Space.touch).alpha(if (enabled) 1f else 0.4f)
            .clickable(remember { MutableInteractionSource() }, null, enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .let { if (quiet) it else it.background(if (filled) c else c.copy(alpha = 0.08f), HudSmallShape).border(1.dp, c.copy(alpha = 0.8f), HudSmallShape) }
                .let { if (filled) it.neonGlow(c, HudSmallShape, 5.dp) else it }
                .defaultMinSize(minHeight = 36.dp)
                .padding(horizontal = if (quiet) Space.xs else Space.m, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) { HudIcon(icon, null, tint = ink, size = 17.dp); if (text.isNotEmpty()) Box(Modifier.width(7.dp)) }
            if (text.isNotEmpty()) HudText(text.uppercase(), color = ink, style = HudType.label, maxLines = 2)
        }
    }
}

/** An icon to press: 48 dp to the finger, [size] to the eye. [framed] draws a key around it. */
@Composable
fun HudIconButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = Pawn.Cyan,
    enabled: Boolean = true,
    size: Dp = 22.dp,
    touch: Dp = Space.touch,
    framed: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier.size(touch).alpha(if (enabled) 1f else 0.35f).clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (framed) Box(Modifier.size(size + 16.dp).background(tint.copy(alpha = 0.06f), HudSmallShape).border(1.dp, tint.copy(alpha = 0.7f), HudSmallShape))
        HudIcon(icon, label, tint = tint, size = size)
    }
}

/** A small status chip that also acts: `REC`, `TAKES`. Lit when [filled]. */
@Composable
fun HudChip(
    text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false,
    icon: ImageVector? = null, onClick: () -> Unit,
) {
    Box(modifier.heightIn(min = Space.touch).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .background(if (filled) color.copy(alpha = 0.18f) else Color.Transparent, HudSmallShape)
                .border(1.dp, color.copy(alpha = color.alpha * 0.85f), HudSmallShape)
                .let { if (filled) it.neonGlow(color, HudSmallShape, 4.dp) else it }
                .defaultMinSize(minHeight = 30.dp)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) { HudIcon(icon, null, tint = color, size = 13.dp); if (text.isNotEmpty()) Box(Modifier.width(6.dp)) }
            if (text.isNotEmpty()) HudText(text, color = color, style = HudType.label, maxLines = 1)
        }
    }
}

/** One of a few options side by side; the [selected] one is lit. */
@Composable
fun HudChoice(text: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Pawn.Cyan, onClick: () -> Unit) {
    val c by animateColorAsState(if (selected) color else Pawn.Muted, tween(160), label = "choice")
    Box(
        modifier.heightIn(min = Space.touch).alpha(if (enabled) 1f else 0.4f).selectable(selected, enabled, Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.background(if (selected) c.copy(alpha = 0.16f) else Color.Transparent, HudSmallShape)
                .border(1.dp, c.copy(alpha = if (selected) 0.9f else 0.45f), HudSmallShape)
                .neonSweep(selected, color)
                .defaultMinSize(minHeight = 32.dp).padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { HudText(text, color = c, style = HudType.label, maxLines = 1) }
    }
}

/** A neon switch: a cut-corner track with a block that slides and lights up. */
@Composable
fun HudToggle(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, on: Color = Pawn.Speak, enabled: Boolean = true, label: String? = null) {
    val t by animateFloatAsState(if (checked) 1f else 0f, tween(150), label = "toggle")
    val c by animateColorAsState(if (checked) on else Pawn.Muted, tween(150), label = "toggle-color")
    Box(
        modifier.size(width = 54.dp, height = Space.touch).alpha(if (enabled) 1f else 0.4f)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { if (label != null) contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier.size(width = 46.dp, height = 24.dp).background(c.copy(alpha = 0.10f + 0.14f * t), HudSmallShape)
                .border(1.dp, c.copy(alpha = 0.55f + 0.4f * t), HudSmallShape)
                .let { if (checked) it.neonGlow(on.copy(alpha = 0.7f), HudSmallShape, 4.dp) else it },
        ) {
            val pad = 5.dp.toPx()
            val w = 15.dp.toPx()
            val x = pad + (size.width - 2 * pad - w) * t
            val cut = 4.dp.toPx()
            val b = size.height - pad
            drawPath(Path().apply { moveTo(x + cut, pad); lineTo(x + w, pad); lineTo(x + w, b - cut); lineTo(x + w - cut, b); lineTo(x, b); lineTo(x, pad + cut); close() }, c)
        }
    }
}

/** The mark of a one-of-many row. With [onClick] null the row around it takes the tap. */
@Composable
fun HudRadio(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier) = Box(
    (if (onClick != null) modifier.size(Space.touch).selectable(selected, role = Role.RadioButton, onClick = onClick) else modifier.size(24.dp)),
    contentAlignment = Alignment.Center,
) {
    val c = if (selected) Pawn.Cyan else Pawn.Muted
    Box(Modifier.size(16.dp).border(1.dp, c, HudSmallShape), contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(8.dp).background(Pawn.Cyan, HudTinyShape))
    }
}

@Composable
fun HudCheck(checked: Boolean, onChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) = Box(
    (if (onChange != null) modifier.size(Space.touch).toggleable(checked, role = Role.Checkbox, onValueChange = onChange) else modifier.size(24.dp)),
    contentAlignment = Alignment.Center,
) {
    Box(Modifier.size(18.dp).background(if (checked) Pawn.Cyan.copy(alpha = 0.15f) else Color.Transparent, HudTinyShape).border(1.dp, if (checked) Pawn.Cyan else Pawn.Muted, HudTinyShape), contentAlignment = Alignment.Center) {
        if (checked) HudIcon(HudIcons.Check, null, size = 14.dp)
    }
}

/** A thin neon progress line. */
@Composable
fun HudProgress(progress: () -> Float, modifier: Modifier = Modifier, color: Color = Pawn.Cyan, thickness: Dp = 3.dp) = Canvas(
    modifier.fillMaxWidth().height(thickness).semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f) },
) {
    drawRect(Pawn.Line)
    drawRect(color, size = Size(size.width * progress().coerceIn(0f, 1f), size.height))
}

/** An unknown wait: a block running along the line. */
@Composable
fun HudBusy(modifier: Modifier = Modifier, color: Color = Pawn.Cyan) {
    val a = rememberBlink(1100)
    Canvas(modifier.fillMaxWidth().height(3.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        drawRect(Pawn.Line)
        val w = size.width * 0.25f
        drawRect(color, Offset((size.width - w) * ((a - 0.25f) / 0.75f), 0f), Size(w, size.height))
    }
}

/**
 * A slider drawn as a power rail. Drag anywhere on it or tap to jump; a vertical swipe still scrolls the
 * page. [marks] (0..1) are ticks on the rail, [buffered] a dimmer fill behind the value. [onDone] fires when
 * the finger lifts; [onValueChange] follows it.
 */
@Composable
fun HudSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    color: Color = Pawn.Cyan,
    label: String? = null,
    marks: List<Float> = emptyList(),
    buffered: Float = 0f,
    onDone: (() -> Unit)? = null,
) {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0 } ?: 1f
    val change by rememberUpdatedState(onValueChange)
    val done by rememberUpdatedState(onDone)
    var held by remember { mutableStateOf(false) }
    fun snap(f: Float): Float {
        val x = f.coerceIn(0f, 1f)
        return valueRange.start + span * if (steps > 0) (x * (steps + 1)).roundToInt() / (steps + 1f) else x
    }
    val grow by animateFloatAsState(if (held) 1f else 0f, tween(120), label = "slider")
    Canvas(
        modifier.fillMaxWidth().height(Space.touch).alpha(if (enabled) 1f else 0.4f)
            .semantics {
                if (label != null) contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                if (enabled) setProgress { change(it.coerceIn(valueRange)); done?.invoke(); true }
            }
            .pointerInput(enabled, valueRange, steps) {
                if (!enabled) return@pointerInput
                val pad = PAD.toPx()
                fun at(x: Float) = snap((x - pad) / (size.width - 2 * pad))
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var moved = false
                    // A sideways move takes the rail; a vertical one is left to the page.
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume(); moved = true; held = true; change(at(c.position.x)) }
                    if (start != null) {
                        horizontalDrag(start.id) { c -> c.consume(); change(at(c.position.x)) }
                    } else if (!moved) {
                        val up = currentEvent.changes.firstOrNull { it.id == down.id }
                        if (up == null || up.isConsumed || up.pressed) return@awaitEachGesture
                        change(at(up.position.x))
                    }
                    held = false
                    done?.invoke()
                }
            },
    ) {
        val pad = PAD.toPx()
        val w = size.width - 2 * pad
        val mid = size.height / 2
        val rail = 3.dp.toPx() + 2.dp.toPx() * grow
        val x = pad + w * ((value - valueRange.start) / span).coerceIn(0f, 1f)
        drawRect(Pawn.Line, Offset(pad, mid - rail / 2), Size(w, rail))
        if (buffered > 0f) drawRect(color.copy(alpha = 0.22f), Offset(pad, mid - rail / 2), Size(w * buffered.coerceAtMost(1f), rail))
        drawRect(color.copy(alpha = 0.16f), Offset(pad, mid - rail * 2), Size(x - pad, rail * 4))
        drawRect(color, Offset(pad, mid - rail / 2), Size(x - pad, rail))
        for (m in marks) drawRect(Pawn.Void, Offset(pad + w * m - 1.dp.toPx(), mid - rail), Size(2.dp.toPx(), rail * 2))
        val kw = 7.dp.toPx() + 2.dp.toPx() * grow
        val kh = 18.dp.toPx() + 6.dp.toPx() * grow
        val cut = 3.dp.toPx()
        drawRect(color.copy(alpha = 0.15f + 0.15f * grow), Offset(x - kw, mid - kh / 2 - 3.dp.toPx()), Size(kw * 2, kh + 6.dp.toPx()))
        drawPath(Path().apply {
            val l = x - kw / 2; val r = x + kw / 2; val t = mid - kh / 2; val b = mid + kh / 2
            moveTo(l + cut, t); lineTo(r, t); lineTo(r, b - cut); lineTo(r - cut, b); lineTo(l, b); lineTo(l, t + cut); close()
        }, if (held) Pawn.Hot else color)
    }
}

private val PAD = 6.dp

/** A labelled text field: a sunken well whose edge lights up while it has the cursor. */
@Composable
fun HudField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    placeholder: String = "",
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else 6,
    minLines: Int = 1,
    enabled: Boolean = true,
    color: Color = Pawn.Cyan,
    icon: ImageVector? = null,
    focus: FocusRequester? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    var active by remember { mutableStateOf(false) }
    val edge by animateColorAsState(if (active) color else Pawn.CyanDim, tween(160), label = "field")
    Column(modifier.alpha(if (enabled) 1f else 0.45f)) {
        if (label.isNotEmpty()) HudText(label, Modifier.padding(bottom = 3.dp), if (active) color else Pawn.Muted, HudType.small)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).background(Pawn.Well, HudSmallShape).border(1.dp, edge, HudSmallShape)
                .let { if (active) it.neonGlow(color.copy(alpha = 0.6f), HudSmallShape, 4.dp) else it }
                .padding(start = Space.m, end = if (trailing == null) Space.m else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) { HudIcon(icon, null, tint = edge, size = 17.dp); Box(Modifier.width(Space.s)) }
            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                if (value.isEmpty() && placeholder.isNotEmpty()) HudText(placeholder, color = Pawn.Muted.copy(alpha = 0.75f), maxLines = 1)
                BasicTextField(
                    value, onValueChange,
                    Modifier.fillMaxWidth().onFocusChanged { active = it.isFocused }.let { if (focus != null) it.focusRequester(focus) else it }
                        .semantics { if (label.isNotEmpty()) contentDescription = label else if (placeholder.isNotEmpty()) contentDescription = placeholder },
                    enabled = enabled, textStyle = HudType.body.copy(color = Pawn.Text), cursorBrush = SolidColor(color),
                    singleLine = singleLine, maxLines = maxLines, minLines = minLines,
                    keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, visualTransformation = visualTransformation,
                )
            }
            trailing?.invoke(this)
        }
    }
}

/**
 * The terminal prompt line: `>` then the text, a neon caret, a glowing edge. Enter sends ([onSend]);
 * [trailing] holds the send and slash keys.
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
        modifier.fillMaxWidth().background(Pawn.Well, HudSmallShape).border(1.dp, accent.copy(alpha = 0.55f), HudSmallShape)
            .neonGlow(accent.copy(alpha = 0.6f), HudSmallShape, 4.dp).padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HudIcon(HudIcons.Chevron, null, tint = accent, size = 14.dp)
        Box(Modifier.width(Space.s))
        Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
            if (value.text.isEmpty()) HudText(placeholder, color = Pawn.Muted.copy(alpha = 0.8f), maxLines = 1)
            BasicTextField(
                value = value, onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().let { if (focus != null) it.focusRequester(focus) else it }.semantics { contentDescription = placeholder },
                textStyle = HudType.body.copy(color = Pawn.Text), cursorBrush = SolidColor(accent), maxLines = 6,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { onSend() }),
            )
        }
        trailing()
    }
}

/**
 * One segment per page, the lit bar sliding with the swipe ([position] = current page + offset, read at draw
 * time so it never recomposes the pages).
 */
@Composable
fun HudTabStrip(labels: List<String>, position: () -> Float, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, color: Color = Pawn.Cyan, selected: Int = position().roundToInt()) {
    Row(
        modifier.fillMaxWidth().height(40.dp).drawBehind {
            val seg = size.width / labels.size.coerceAtLeast(1)
            val x = position().coerceIn(0f, (labels.size - 1).toFloat().coerceAtLeast(0f)) * seg
            val y = size.height - 1.dp.toPx()
            drawLine(Pawn.Line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            val inset = seg * 0.16f
            drawLine(color.copy(alpha = 0.18f), Offset(x + inset, y), Offset(x + seg - inset, y), 6.dp.toPx())
            drawLine(color, Offset(x + inset, y), Offset(x + seg - inset, y), 2.dp.toPx())
        },
    ) {
        labels.forEachIndexed { i, l ->
            Box(
                Modifier.weight(1f).height(40.dp).selectable(i == selected, role = Role.Tab) { onSelect(i) }.semantics { stateDescription = if (i == selected) "open" else "" },
                contentAlignment = Alignment.Center,
            ) { HudText(l.uppercase(), color = if (i == selected) color else Pawn.Muted, style = HudType.label, maxLines = 1) }
        }
    }
}

/** The caret of a page's text input or a live marker: a small square dot. */
@Composable
fun HudDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) = Box(modifier.size(size).background(color, HudTinyShape))


/** A one-line field that hands its text over on the keyboard's done key. */
@Composable
fun HudLine(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, icon: ImageVector? = null, focus: FocusRequester? = null, onDone: () -> Unit) = HudField(
    value, onChange, modifier, placeholder = placeholder, singleLine = true, icon = icon, focus = focus,
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }),
)
