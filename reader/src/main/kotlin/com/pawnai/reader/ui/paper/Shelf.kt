package com.pawnai.reader.ui.paper

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The sides of the main screen on one trace: it runs under all of them and lifts the open one up. */
@Composable
fun <T> TabStrip(tabs: List<Triple<T, String, Icon>>, value: T, onPick: (T) -> Unit) {
    val at = tabs.indexOfFirst { it.first == value }
    Row(
        Modifier.fillMaxWidth().height(54.dp).drawBehind {
            val w = size.width / tabs.size
            val low = size.height - 1.dp.toPx()
            val high = 5.dp.toPx()
            val c = 9.dp.toPx()
            val l = w * at + 6.dp.toPx()
            val r = w * (at + 1) - 6.dp.toPx()
            val open = Path().apply { moveTo(l, low); lineTo(l, high + c); lineTo(l + c, high); lineTo(r, high); lineTo(r, low); close() }
            drawPath(open, Paper.Ink)
            drawPath(Path().apply { moveTo(0f, low); lineTo(size.width, low) }, Paper.Ink, style = Stroke(2.dp.toPx()))
            // The joints of the trace, between the tabs that are closed.
            for (i in 1 until tabs.size) if (i != at && i != at + 1) hatch(Offset(w * i - 3.dp.toPx(), size.height * 0.36f), Size(6.dp.toPx(), size.height * 0.36f), 3.dp.toPx(), Paper.Ink)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((v, name, icon) in tabs) Row(
            Modifier.weight(1f).fillMaxHeight().tap(name) { onPick(v) }.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
        ) {
            val on = v == value
            PaperIcon(icon, size = 19.dp, color = if (on) Paper.Sheet else Paper.Ink)
            PaperText(if (on) "// ${name.uppercase()}" else name.uppercase(), PaperType.label, lines = 1, invert = on)
        }
    }
}

/** A book's cover in the panel's greys, cropped to its box; one without a cover gets a woodcut. */
@Composable
fun BookCover(cover: Bitmap?, seed: String, modifier: Modifier = Modifier) {
    if (cover == null) { CoverScene(seed, modifier); return }
    val image = remember(cover) { cover.asImageBitmap() }
    Canvas(modifier) {
        val k = maxOf(size.width / image.width, size.height / image.height)
        val w = (size.width / k).roundToInt().coerceAtMost(image.width)
        val h = (size.height / k).roundToInt().coerceAtMost(image.height)
        drawImage(
            image, IntOffset((image.width - w) / 2, 0), IntSize(w, h), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            colorFilter = GREY, filterQuality = FilterQuality.Medium,
        )
        drawRect(Paper.Ink, style = Stroke(1.6.dp.toPx()))
    }
}

/** What a line of a list is about, in a word: black for what waits for the user. */
@Composable
fun Tag(text: String, filled: Boolean = false, modifier: Modifier = Modifier) {
    Box(modifier.background(if (filled) Paper.Ink else Paper.Sheet, SmallCut).border(1.2.dp, Paper.Ink, SmallCut).padding(horizontal = Space.s, vertical = 3.dp), contentAlignment = Alignment.Center) {
        PaperText(text.uppercase(), PaperType.micro.copy(color = Paper.Ink), lines = 1, invert = filled)
    }
}

/** Grey, with a little more contrast than a screen needs. */
private val GREY = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }.also { m -> for (r in 0..2) { for (c in 0..2) m[r, c] = m[r, c] * 1.15f; m[r, 4] = -12f } })
