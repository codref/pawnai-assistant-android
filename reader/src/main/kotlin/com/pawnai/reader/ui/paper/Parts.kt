package com.pawnai.reader.ui.paper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@Composable
fun PaperText(text: String, style: TextStyle = PaperType.body, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE, invert: Boolean = false, align: TextAlign = TextAlign.Unspecified) {
    BasicText(text, modifier, style.merge(TextStyle(textAlign = align, color = if (invert) Paper.Sheet else style.color)), maxLines = lines, overflow = TextOverflow.Ellipsis)
}

/** A tap without ripple: on e-ink a ripple is only a smear. */
@Composable
fun Modifier.tap(label: String? = null, enabled: Boolean = true, onTap: () -> Unit): Modifier =
    clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onTap)

/** The black bar on top of a page: title, a trace, and what can be done here. */
@Composable
fun PaperBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(56.dp).background(Paper.Ink).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(Icon.Back, "Back", invert = true, onTap = onBack)
        // Title and trace share what the actions leave, so the actions stay at the edge.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            PaperText(title.uppercase(), PaperType.title, Modifier.padding(start = if (onBack == null) Space.l else Space.xs, end = Space.m), lines = 1, invert = true)
            Canvas(Modifier.weight(1f).height(56.dp)) {
                if (size.width > 60.dp.toPx()) {
                    val y = size.height * 0.5f
                    val p = Path().apply { moveTo(0f, y); lineTo(size.width * 0.5f, y); lineTo(size.width * 0.5f + 8.dp.toPx(), y + 8.dp.toPx()); lineTo(size.width - 12.dp.toPx(), y + 8.dp.toPx()) }
                    drawPath(p, Paper.Mist, style = Stroke(1.dp.toPx()))
                    drawRect(Paper.Mist, Offset(size.width - 12.dp.toPx(), y + 6.dp.toPx()), Size(4.dp.toPx(), 4.dp.toPx()))
                }
            }
        }
        actions()
    }
}

@Composable
fun IconButton(icon: Icon, label: String, modifier: Modifier = Modifier, invert: Boolean = false, on: Boolean = false, enabled: Boolean = true, onTap: () -> Unit) {
    Box(
        modifier.size(Space.touch).semantics { contentDescription = label }.tap(label, enabled, onTap)
            .then(if (on) Modifier.padding(5.dp).background(if (invert) Paper.Sheet else Paper.Ink, SmallCut) else Modifier),
        contentAlignment = Alignment.Center,
    ) { PaperIcon(icon, color = if (!enabled) Paper.Mist else if (invert != on) Paper.Sheet else Paper.Ink) }
}

@Composable
fun PaperButton(text: String, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true, icon: Icon? = null, onTap: () -> Unit) {
    Row(
        modifier.defaultMinSize(minHeight = Space.touch).tap(text, enabled, onTap)
            .background(if (filled && enabled) Paper.Ink else Paper.Sheet, SmallCut).border(if (enabled) 1.6.dp else 1.dp, if (enabled) Paper.Ink else Paper.Mist, SmallCut)
            .padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) PaperIcon(icon, size = 20.dp, color = if (!enabled) Paper.Mist else if (filled) Paper.Sheet else Paper.Ink)
        PaperText(text.uppercase(), if (enabled) PaperType.label else PaperType.label.copy(color = Paper.Mist), lines = 1, invert = filled && enabled)
    }
}

/** One of a few: the chosen one is black. */
@Composable
fun <T> Choice(options: List<Pair<T, String>>, value: T, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        for ((v, text) in options) Box(
            Modifier.defaultMinSize(minHeight = Space.touch).tap(text) { onPick(v) }.padding(vertical = 5.dp)
                .background(if (v == value) Paper.Ink else Paper.Sheet, SmallCut).border(1.2.dp, Paper.Ink, SmallCut).padding(horizontal = Space.m, vertical = Space.s),
            contentAlignment = Alignment.Center,
        ) { PaperText(text.uppercase(), PaperType.label, lines = 1, invert = v == value) }
    }
}

@Composable
fun Toggle(text: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = Space.touch).tap(text) { onChange(!on) }.padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            PaperText(text)
            if (note.isNotEmpty()) PaperText(note, PaperType.micro)
        }
        Box(Modifier.padding(start = Space.m).size(30.dp).background(if (on) Paper.Ink else Paper.Sheet, SmallCut).border(1.6.dp, Paper.Ink, SmallCut), contentAlignment = Alignment.Center) {
            if (on) PaperIcon(Icon.Check, size = 20.dp, color = Paper.Sheet)
        }
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false, digits: Boolean = false, lines: Int = 1,
    action: ImeAction = ImeAction.Done, onDone: () -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var shown by remember { mutableStateOf(false) }
    // The panel keeps its last picture: what is typed must not be on it when the device goes to sleep.
    if (secret) LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { shown = false }
    Column(modifier) {
        PaperText(label.uppercase(), PaperType.micro, Modifier.padding(bottom = Space.xs))
        Row(Modifier.border(1.6.dp, Paper.Ink, SmallCut), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value, onChange, Modifier.weight(1f).semantics { contentDescription = label }, textStyle = PaperType.body, singleLine = lines == 1, minLines = lines, maxLines = maxOf(lines, 8),
                cursorBrush = SolidColor(Paper.Ink),
                keyboardOptions = KeyboardOptions(
                    capitalization = if (lines > 1) KeyboardCapitalization.Sentences else KeyboardCapitalization.None, autoCorrectEnabled = lines > 1 && !secret,
                    keyboardType = if (secret && digits) KeyboardType.NumberPassword else if (secret) KeyboardType.Password else if (digits) KeyboardType.Number else KeyboardType.Text,
                    imeAction = if (lines > 1) ImeAction.Default else action,
                ),
                keyboardActions = KeyboardActions(onAny = { onDone(); if (action == ImeAction.Search) keyboard?.hide() else defaultKeyboardAction(action) }),
                visualTransformation = if (secret && !shown) PasswordVisualTransformation('▪') else VisualTransformation.None,
                decorationBox = { inner -> Box(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.m)) { inner() } },
            )
            if (secret) (if (shown) "Hide what is typed" else "Show what is typed").let { what ->
                Box(Modifier.size(Space.touch).semantics { contentDescription = what }.tap(what) { shown = !shown }, contentAlignment = Alignment.Center) { PaperIcon(if (shown) Icon.EyeOff else Icon.Eye) }
            }
        }
    }
}

/** Progress as filled and hatched cells: readable without a single grey. */
@Composable
fun Meter(part: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(10.dp)) {
        val x = size.width * part.coerceIn(0f, 1f)
        hatch(Offset.Zero, size)
        drawRect(Paper.Ink, size = Size(x, size.height))
        drawRect(Paper.Ink, style = Stroke(1.dp.toPx()))
    }
}

fun DrawScope.hatch(at: Offset, area: Size, gap: Float = 5.dp.toPx(), color: androidx.compose.ui.graphics.Color = Paper.Mist) {
    clipRect(at.x, at.y, at.x + area.width, at.y + area.height) {
        var x = at.x - area.height
        while (x < at.x + area.width) { drawLine(color, Offset(x, at.y + area.height), Offset(x + area.height, at.y), 1.dp.toPx()); x += gap }
    }
}

/** Corner brackets around something that asks for attention. */
fun Modifier.brackets(length: Int = 18): Modifier = drawBehind {
    val l = length.dp.toPx()
    val w = 2.4.dp.toPx()
    for (x in listOf(0f, size.width)) for (y in listOf(0f, size.height)) {
        drawLine(Paper.Ink, Offset(x, y), Offset(if (x == 0f) l else x - l, y), w)
        drawLine(Paper.Ink, Offset(x, y), Offset(x, if (y == 0f) l else y - l), w)
    }
}

/** A sheet over the page. The page behind stays as it is: no scrim, no motion. */
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().tap("Close", onTap = onClose), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(Space.xl).widthIn(max = 560.dp).fillMaxWidth().tap {}.background(Paper.Sheet, LargeCut).border(2.4.dp, Paper.Ink, LargeCut)) {
            Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.xl), verticalAlignment = Alignment.CenterVertically) {
                PaperText(title.uppercase(), PaperType.title, Modifier.weight(1f), lines = 1)
                IconButton(Icon.Close, "Close", onTap = onClose)
            }
            Box(Modifier.fillMaxWidth().height(1.6.dp).background(Paper.Ink))
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m), content = content)
        }
    }
}

/** Page buttons under a list. Lists turn pages: nothing scrolls on e-ink. */
@Composable
fun Turner(
    page: Int, pages: Int, modifier: Modifier = Modifier, middle: String = "", under: String = "", open: Boolean = false, onMiddle: (() -> Unit)? = null,
    back: Pair<String, () -> Unit>? = null, onTurn: (Int) -> Unit,
) {
    Row(modifier.fillMaxWidth().height(56.dp).drawBehind { drawLine(Paper.Ink, Offset.Zero, Offset(size.width, 0f), 1.6.dp.toPx()) }, verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icon.Back, "Previous page", Modifier.padding(start = Space.s), enabled = page > 0) { onTurn(-1) }
        // The way back to a place that was left, where the thumb is.
        if (back != null) PaperButton(back.first, icon = Icon.Undo, onTap = back.second)
        val text = middle.ifEmpty { "${page + 1} / ${maxOf(1, pages)}" }
        if (onMiddle == null) PaperText(text, PaperType.label, Modifier.weight(1f), lines = 1, align = TextAlign.Center)
        else Row(Modifier.weight(1f).height(56.dp).tap("Go to a page or chapter", onTap = onMiddle), horizontalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.background(if (open) Paper.Ink else Paper.Sheet, SmallCut).padding(Space.xs)) { PaperIcon(Icon.Ruler, color = if (open) Paper.Sheet else Paper.Ink) }
            Column(Modifier.weight(1f, fill = false)) {
                PaperText(text, PaperType.label, lines = 1)
                if (under.isNotEmpty()) PaperText(under, PaperType.micro, lines = 1)
            }
        }
        IconButton(Icon.Next, "Next page", Modifier.padding(end = Space.s), enabled = page < pages - 1) { onTurn(1) }
    }
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Canvas(Modifier.size(9.dp)) { drawRect(Paper.Ink) }
        PaperText(text.uppercase(), PaperType.label, lines = 1)
        Canvas(Modifier.weight(1f).height(1.dp)) { drawRect(Paper.Mist) }
    }
}

/** Nothing here: what that means and what to do. */
@Composable
fun Nothing(title: String, text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).brackets().padding(PaddingValues(Space.xl)), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.m)) {
            PaperText(title.uppercase(), PaperType.title, align = TextAlign.Center)
            PaperText(text, PaperType.body, align = TextAlign.Center)
        }
    }
}
