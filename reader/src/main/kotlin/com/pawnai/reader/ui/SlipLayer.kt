package com.pawnai.reader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Ink
import com.pawnai.reader.page.EpdDriver
import com.pawnai.reader.page.PageView
import com.pawnai.reader.page.SlipPad
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.IconButton
import com.pawnai.reader.ui.paper.LargeCut
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperIcon
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.hatch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A post-it over the page: a canvas of its own for what the margin has no room for, wired to its lines by a trace.
 * It goes in the same box as [view]. [note] may be new: it is kept from the first stroke on. While it is open the
 * page below does not answer, so a resting hand turns nothing.
 */
@Composable
fun SlipLayer(view: PageView, epd: EpdDriver, note: Annotation, onNote: (Annotation) -> Unit, onTouched: () -> Unit, onDetails: (() -> Unit)?, onClose: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val now by rememberUpdatedState(note)
    var erasing by remember(note.id) { mutableStateOf(false) }
    var moved by remember(note.id) { mutableStateOf(Offset.Zero) }
    val steps = remember(note.id) { intArrayOf(0) }
    val pad = remember(note.id) {
        SlipPad(context, epd).apply {
            onInk = { steps[0]++; view.slip(now, it) }
            show(view.slip(note))
        }
    }
    pad.onTouched = onTouched
    var tall by remember(note.id) { mutableFloatStateOf(max(TALL, (view.slip(note).maxOfOrNull { it.box.bottom } ?: 0f) + 70f)) }
    DisposableEffect(note.id) { view.quiet(); view.held = true; onDispose { view.held = false } }
    BackHandler(onBack = onClose)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The page below rests: being hit here is enough. Nothing may be consumed, the pad shares its events with this.
        Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
        fun px(dp: Float) = dp * density.density
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val wide = minOf(px(Ink.SLIP), w - px(2 * EDGE))
        val unit = wide / Ink.SLIP
        val bars = px(48f + 48f + 2f)
        val room = (h - bars - px(2 * EDGE)) / unit
        val canvas = tall.coerceAtMost(room)
        val high = canvas * unit + bars
        val spot = remember(note.anchor) { view.spot(note) }
        val trace = view.trace
        // Chosen once: with every line more or less it would jump away from under the finger.
        val home = remember(note.id, w, h) {
            Offset(
                if (trace > w / 2) w - wide - px(EDGE) else px(EDGE),
                when {
                    spot == null -> (h - high) / 2
                    spot.bottom + px(16f) + high <= h -> spot.bottom + px(16f)
                    spot.top - px(16f) - high >= 0 -> spot.top - px(16f) - high
                    else -> h - high - px(EDGE)
                },
            )
        }
        val at = Offset((home.x + moved.x).coerceIn(0f, max(0f, w - wide)), (home.y + moved.y).coerceIn(0f, max(0f, h - high)))

        if (spot != null) Canvas(Modifier.fillMaxSize()) {
            // The wire: a bar along the lines it belongs to, and a trace from there to the post-it.
            val u = 1.dp.toPx()
            drawRect(Paper.Ink, Offset(trace - 2 * u, spot.top + 3 * u), Size(4 * u, spot.height() - 6 * u))
            val up = at.y + high <= spot.top
            if (up || at.y >= spot.bottom) {
                val from = if (up) spot.top + 3 * u else spot.bottom - 3 * u
                val edge = if (up) at.y + high else at.y
                val way = if (up) -1 else 1
                val x = trace.coerceIn(at.x + 40 * u, at.x + wide - 40 * u)
                val jog = minOf(kotlin.math.abs(edge - from) / 2, 6 * u)
                drawPath(Path().apply { moveTo(trace, from); lineTo(trace, edge - way * jog * 2); lineTo(x, edge - way * jog); lineTo(x, edge) }, Paper.Ink, style = Stroke(2 * u))
                drawRect(Paper.Ink, Offset(x - 4 * u, edge - 4 * u), Size(8 * u, 8 * u))
            }
        }

        Column(
            Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }.width(with(density) { wide.toDp() })
                // Halftone for a shadow: it floats.
                .drawBehind { val o = 9.dp.toPx(); hatch(Offset(o, o), size, 4.dp.toPx(), Paper.Ash) }
                .background(Paper.Sheet, LargeCut).border(2.4.dp, Paper.Ink, LargeCut),
        ) {
            val lines = view.lines(note)
            Row(Modifier.fillMaxWidth().height(48.dp).background(Paper.Ink, LargeCut), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).height(48.dp).padding(start = Space.l).pointerInput(note.id) {
                        // It jumps when it is let go: following the finger would only smear.
                        var by = Offset.Zero
                        detectDragGestures(onDragStart = { by = Offset.Zero; onTouched() }, onDragEnd = { pad.quiet(); moved += by }) { c, d -> c.consume(); by += d }
                    },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
                ) {
                    PaperIcon(Icon.Slip, size = 20.dp, color = Paper.Sheet)
                    PaperText(if (note.noteOnly) "NOTE" else "HIGHLIGHT", PaperType.title, lines = 1, invert = true)
                    if (note.noteOnly && lines != null) PaperText("// " + linesText(lines.first), PaperType.label, lines = 1, invert = true)
                }
                IconButton(Icon.Eraser, "Eraser", invert = true, on = erasing) { erasing = !erasing; pad.erasing = erasing; pad.quiet() }
                IconButton(Icon.Undo, "Undo the last stroke", invert = true) { if (steps[0] > 0) { steps[0]--; view.undo(); pad.show(view.slip(view.note(note.id))) } }
                if (onDetails != null) IconButton(Icon.Contents, "What it says", invert = true, onTap = onDetails)
                IconButton(Icon.Close, "Fold the post-it", Modifier.padding(end = Space.s), invert = true, onTap = onClose)
            }
            AndroidView({ pad }, Modifier.padding(horizontal = 2.dp).fillMaxWidth().height(with(density) { (canvas * unit).toDp() }))
            Box(Modifier.fillMaxWidth().height(2.dp).background(Paper.Ink))
            Row(Modifier.fillMaxWidth().height(48.dp).padding(start = Space.xl, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
                PaperText("“${note.anchor?.exact.orEmpty()}”", PaperType.micro, Modifier.weight(1f).padding(end = Space.s), lines = 1)
                if (note.noteOnly && lines != null) LineStepper(lines) { pad.quiet(); onNote(view.cover(note, it)) }
                IconButton(Icon.Taller, "More room", enabled = canvas < room - 1f) { pad.quiet(); tall = (canvas + MORE).coerceAtMost(room) }
            }
        }
    }
}

/** Fewer or more lines for a note. */
@Composable
fun LineStepper(lines: Pair<IntRange, Int>, onCount: (Int) -> Unit) {
    val (on, all) = lines
    val n = on.count()
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icon.Minus, "One line less", enabled = n > 1) { onCount(n - 1) }
        PaperText(if (n == 1) "1 LINE" else "$n LINES", PaperType.label, lines = 1)
        IconButton(Icon.Plus, "One line more", enabled = on.last < all - 1) { onCount(n + 1) }
    }
}

fun linesText(on: IntRange) = if (on.first == on.last) "LINE ${on.first + 1}" else "LINES ${on.first + 1}-${on.last + 1}"

private const val TALL = 250f
private const val MORE = 150f
private const val EDGE = 14f
