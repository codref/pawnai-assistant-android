package com.pawnai.reader.ui

import android.app.Activity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.pawnai.reader.core.share
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperIcon
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.hatch
import com.pawnai.reader.ui.paper.tap

/**
 * What surrounds a page that is read. In full: [bar], page, [foot]. [reduced]: the page and a thin [line]; while
 * [shown], the bar and the foot lie over the page, so that the text does not move for them. The page is composed at
 * the same place either way: it is only set again because its height changes.
 */
@Composable
fun ReadingFrame(
    reduced: Boolean, shown: Boolean, bar: @Composable () -> Unit, foot: @Composable () -> Unit, line: @Composable () -> Unit, navigator: (@Composable () -> Unit)?,
    page: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    if (reduced) NoStatusBar()
    Box(Modifier.fillMaxSize()) {
        Column {
            if (!reduced) bar()
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                page()
                if (!reduced && navigator != null) Box(Modifier.align(Alignment.BottomCenter)) { navigator() }
            }
            // As high before there is anything to say: the page would be set twice otherwise.
            Box(Modifier.fillMaxWidth().heightIn(min = if (reduced) LINE else FOOT)) { if (reduced) line() else Column { foot() } }
        }
        // What is touched between the buttons must not reach the page below.
        if (reduced && shown) {
            Box(Modifier.align(Alignment.TopCenter).tap {}) { bar() }
            Column(Modifier.align(Alignment.BottomCenter).tap {}.background(Paper.Sheet)) { navigator?.invoke(); foot() }
        }
    }
}

/** The device's own bar leaves with the rest, and is back with the next screen. A swipe from the top still shows it. */
@Composable
private fun NoStatusBar() {
    val window = (LocalContext.current as? Activity)?.window ?: return
    val view = LocalView.current
    DisposableEffect(window) {
        val bars = WindowInsetsControllerCompat(window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.statusBars())
        onDispose { bars.show(WindowInsetsCompat.Type.statusBars()) }
    }
}

/** Something the thin line has to say: a tool that is on, a way back. A touch ends it, or goes there. */
class Sign(val icon: Icon, val text: String, val onTap: () -> Unit)

/** The tool that is on, when the bar that shows it is away. */
fun toolSign(writeOnly: Boolean, erasing: Boolean, picking: Boolean, onEnd: () -> Unit): Sign? = when {
    writeOnly -> Sign(Icon.Pen, "HANDWRITING", onEnd)
    erasing -> Sign(Icon.Eraser, "ERASER", onEnd)
    picking -> Sign(Icon.Slip, "TOUCH A LINE", onEnd)
    else -> null
}

/** All that is left of the controls: where one is, in one line. */
@Composable
fun ThinLine(page: Int, pages: Int, signs: List<Sign>, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(LINE).tap("Go to a page or chapter", onTap = onTap), verticalAlignment = Alignment.CenterVertically) {
        for (s in signs) Row(
            Modifier.fillMaxHeight().tap(s.text, onTap = s.onTap).background(Paper.Ink).padding(horizontal = Space.s), Arrangement.spacedBy(Space.xs), Alignment.CenterVertically,
        ) { PaperIcon(s.icon, size = 14.dp, color = Paper.Sheet); PaperText(s.text, PaperType.micro, lines = 1, invert = true) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxWidth().height(LINE)) {
                val high = 4.dp.toPx()
                val y = (size.height - high) / 2
                hatch(Offset(0f, y), Size(size.width, high))
                drawRect(Paper.Ink, Offset(0f, y), Size(size.width * share(page, pages), high))
            }
            PaperText("$page / $pages", PaperType.micro.copy(color = Paper.Ink), Modifier.background(Paper.Sheet).padding(horizontal = Space.s), lines = 1)
        }
    }
}

private val LINE = 24.dp
/** The meter and the page controls. */
private val FOOT = 61.dp
