package com.pawnai.reader.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.IconButton
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperButton
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.SmallCut
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.hatch
import com.pawnai.reader.ui.paper.tap
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** A chapter on the ruler: the page it starts on, from 1. */
class Tick(val page: Int, val title: String, val level: Int = 1)

/** A way to one side and the other; null when there is nothing there. */
class Steps(val back: (() -> Unit)?, val on: (() -> Unit)?)

/** Where one is inside a chapter, from 0. */
class Inner(val at: Int, val count: Int, val onPick: (Int) -> Unit)

/**
 * The way through a document, over the lower part of the page: the page above follows every move, so one sees where
 * one is before leaving this. Pages count from 1.
 */
@Composable
fun Navigator(
    page: Int, pages: Int, /** The open chapter: two may share a page. */ here: String, ticks: List<Tick>, marks: List<Int>, chapters: Steps, marked: Steps, inner: Inner?, place: Pair<String, () -> Unit>?,
    onGo: (Int) -> Unit, onContents: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier,
) {
    /** Under the finger, or let go and still on its way. */
    var aim by remember { mutableStateOf<Int?>(null) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(page) { if (!held) aim = null }
    LaunchedEffect(aim, held) { if (aim != null && !held) { delay(2_500); aim = null } }
    val shown = aim ?: page
    Column(modifier.fillMaxWidth().tap {}.background(Paper.Sheet)) {
        Box(Modifier.fillMaxWidth().height(2.4.dp).background(Paper.Ink))
        Column(Modifier.padding(start = Space.l, end = Space.l, top = Space.m, bottom = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Column(Modifier.weight(1f)) {
                    PaperText((if (shown == page) here else ticks.lastOrNull { it.page <= shown }?.title.orEmpty()).ifBlank { "Go to" }, PaperType.name, lines = 1)
                    PaperText("PAGE $shown / $pages    ${percent(shown, pages)}", PaperType.label, lines = 1)
                }
                // Up here it can come and go without moving what the finger is on.
                if (place != null) PaperButton(place.first, onTap = place.second)
                PaperButton("Contents", icon = Icon.Contents, onTap = onContents)
                IconButton(Icon.Close, "Close", onTap = onClose)
            }
            Ruler(page, shown, pages, ticks, marks, onAim = { aim = it; held = true }, onDrop = { held = false; if (aim == page) aim = null else aim?.let(onGo) })
            Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                Stepper("Chapter", chapters, Modifier.weight(1f))
                Stepper("Mark", marked, Modifier.weight(1f))
            }
            if (inner != null && inner.count > 1) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                PaperText("IN THIS CHAPTER\n${inner.at + 1} / ${inner.count}", PaperType.micro)
                Cells(inner, Modifier.weight(1f))
            }
            Digits(pages, onGo)
        }
    }
}

fun percent(page: Int, pages: Int): String = "${(com.pawnai.reader.core.share(page, pages) * 100).roundToInt()} %"

/** The whole book as a rule: chapters notched above, marks below. A finger on it picks a page, letting go goes there. */
@Composable
private fun Ruler(page: Int, shown: Int, pages: Int, ticks: List<Tick>, marks: List<Int>, onAim: (Int) -> Unit, onDrop: () -> Unit) {
    val aim by rememberUpdatedState(onAim)
    val drop by rememberUpdatedState(onDrop)
    Canvas(
        Modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "Ruler of the whole document" }.pointerInput(pages) {
            val edge = EDGE.dp.toPx()
            fun at(x: Float) = (((x - edge) / (size.width - 2 * edge)).coerceIn(0f, 1f) * (pages - 1)).roundToInt() + 1
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                var last = at(down.position.x)
                var drawn = SystemClock.uptimeMillis()
                aim(last)
                while (true) {
                    val e = awaitPointerEvent()
                    val p = e.changes.firstOrNull { it.id == down.id } ?: break
                    p.consume()
                    val now = at(p.position.x)
                    // The panel follows a few times a second, not more: every step in between would only smear.
                    if (now != last && (!p.pressed || SystemClock.uptimeMillis() - drawn > 120)) { last = now; drawn = SystemClock.uptimeMillis(); aim(now) }
                    if (!p.pressed) break
                }
                drop()
            }
        },
    ) {
        val edge = EDGE.dp.toPx()
        val wide = size.width - 2 * edge
        fun x(p: Int) = edge + wide * (p - 1) / (pages - 1).coerceAtLeast(1)
        val top = 22.dp.toPx()
        val high = 16.dp.toPx()
        hatch(Offset(edge, top), Size(wide, high))
        drawRect(Paper.Ink, Offset(edge, top), Size(x(shown) - edge, high))
        drawRect(Paper.Ink, Offset(edge, top), Size(wide, high), style = Stroke(1.2.dp.toPx()))
        // More notches than fit would be a black bar.
        val few = ticks.takeIf { it.size <= 90 } ?: ticks.filter { it.level <= 1 }.takeIf { it.size in 2..90 }.orEmpty()
        for (t in few) { val at = x(t.page); drawLine(Paper.Ink, Offset(at, top), Offset(at, top - (if (t.level <= 1) 10 else 6).dp.toPx()), (if (t.level <= 1) 2 else 1).dp.toPx()) }
        val low = top + high + 12.dp.toPx()
        for (m in marks.distinct()) {
            val at = x(m)
            drawPath(Path().apply { moveTo(at, low); lineTo(at + 4.dp.toPx(), low + 8.dp.toPx()); lineTo(at - 4.dp.toPx(), low + 8.dp.toPx()); close() }, Paper.Ink)
        }
        // Where the page is, while the finger is elsewhere.
        if (page != shown) drawRect(Paper.Ink, Offset(x(page) - 4.dp.toPx(), top - 4.dp.toPx()), Size(8.dp.toPx(), high + 8.dp.toPx()), style = Stroke(1.4.dp.toPx()))
        val thumb = Size(10.dp.toPx(), high + 20.dp.toPx())
        drawRect(Paper.Sheet, Offset(x(shown) - thumb.width / 2 - 2.dp.toPx(), top - 12.dp.toPx()), Size(thumb.width + 4.dp.toPx(), thumb.height + 4.dp.toPx()))
        drawRect(Paper.Ink, Offset(x(shown) - thumb.width / 2, top - 10.dp.toPx()), thumb)
    }
}

/** The pages of the open chapter, one cell each. */
@Composable
private fun Cells(inner: Inner, modifier: Modifier = Modifier) {
    val pick by rememberUpdatedState(inner.onPick)
    val n = inner.count
    Canvas(
        modifier.height(40.dp).semantics { contentDescription = "Pages of this chapter" }.pointerInput(n) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                var x = down.position.x
                while (true) {
                    val p = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    p.consume()
                    x = p.position.x
                    if (!p.pressed) break
                }
                pick((x / size.width * n).toInt().coerceIn(0, n - 1))
            }
        },
    ) {
        val step = size.width / n
        val gap = if (step > 8.dp.toPx()) 2.dp.toPx() else 0f
        val y = 8.dp.toPx()
        val high = size.height - 2 * y
        for (i in 0 until n) when {
            i == inner.at -> drawRect(Paper.Ink, Offset(i * step, y - 4.dp.toPx()), Size((step - gap).coerceAtLeast(3.dp.toPx()), high + 8.dp.toPx()))
            gap > 0f -> drawRect(Paper.Ink, Offset(i * step, y), Size(step - gap, high), style = Stroke(1.dp.toPx()))
        }
        // Too many for cells of their own: a plain rule.
        if (gap == 0f) drawRect(Paper.Ink, Offset(0f, y), Size(size.width, high), style = Stroke(1.dp.toPx()))
    }
}

@Composable
private fun Stepper(name: String, steps: Steps, modifier: Modifier = Modifier) {
    Row(modifier.border(1.6.dp, Paper.Ink, SmallCut), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icon.Back, "Previous ${name.lowercase()}", enabled = steps.back != null) { steps.back?.invoke() }
        PaperText(name.uppercase(), PaperType.label, Modifier.weight(1f), lines = 1, align = TextAlign.Center)
        IconButton(Icon.Next, "Next ${name.lowercase()}", enabled = steps.on != null) { steps.on?.invoke() }
    }
}

/** A page by its number. Keys of our own: the device's keyboard would cover the page and draw itself in grey. */
@Composable
private fun Digits(pages: Int, onGo: (Int) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val n = typed.toIntOrNull()
    val keys: @Composable RowScope.() -> Unit = {
        for (k in "1234567890") Box(
            Modifier.weight(1f).height(48.dp).tap("$k") { if (typed.length < "$pages".length) typed = (typed + k).trimStart('0') }.border(1.2.dp, Paper.Ink, SmallCut), contentAlignment = Alignment.Center,
        ) { PaperText("$k", PaperType.label) }
    }
    val rest: @Composable RowScope.() -> Unit = {
        IconButton(Icon.Eraser, "Delete the last digit", enabled = typed.isNotEmpty()) { typed = typed.dropLast(1) }
        PaperText(typed.ifEmpty { "- - -" }, PaperType.title, Modifier.width(72.dp), lines = 1, align = TextAlign.Center)
        PaperButton("Go", filled = true, enabled = n != null && n in 1..pages) { typed = ""; onGo(n!!) }
    }
    BoxWithConstraints {
        val gap = Arrangement.spacedBy(Space.xs)
        if (maxWidth >= 540.dp) Row(horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) { keys(); rest() }
        else Column(verticalArrangement = gap) { Row(horizontalArrangement = gap, content = keys); Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically, rest) }
    }
}

private const val EDGE = 8
