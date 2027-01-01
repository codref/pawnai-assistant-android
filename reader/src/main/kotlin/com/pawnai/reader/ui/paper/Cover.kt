package com.pawnai.reader.ui.paper

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect

/**
 * The portal's neon scene (sun, skyline, grid) as a woodcut: lines and hatching only. The same words give the
 * same scene, here and there (portal/src/lib/coverArt.ts; FNV-1a over UTF-16).
 */
private class Scene(seed: String) {
    private var h = seed.ifBlank { "♪" }.lowercase().fold(-2128831035) { n, c -> (n xor c.code) * 16777619 }.toLong() and 0xFFFFFFFFL
    private fun take(n: Int): Int {
        val v = (h % n).toInt()
        h = ((h.toInt() xor (h ushr 7).toInt()) * -1640531535).toLong() and 0xFFFFFFFFL
        return v
    }

    init { take(8); take(5) } // the two inks, which paper does not have
    val sunY = 34 + take(16)
    val sunR = 14 + take(12)
    val bars = List(9) { 4 + take(22) }
}

private fun DrawScope.paint(s: Scene, u: Float, w: Float, h: Float) {
    val thin = Stroke(1.2f * density)
    val cx = w / 2
    val ground = 66 * u
    // The sun, cut into bands from its middle down.
    drawCircle(Paper.Ink, s.sunR * u, Offset(cx, s.sunY * u), style = thin)
    var y = -s.sunR.toFloat()
    while (y < s.sunR) {
        val half = kotlin.math.sqrt((s.sunR * s.sunR - y * y).coerceAtLeast(0f))
        drawLine(Paper.Ink, Offset(cx - half * u, (s.sunY + y) * u), Offset(cx + half * u, (s.sunY + y) * u), (0.5f + (y + s.sunR) / s.sunR * 0.7f) * density)
        y += 2.6f
    }
    val step = w / s.bars.size
    s.bars.forEachIndexed { i, b ->
        val at = Offset(i * step + u, ground - b * u)
        val area = Size(step - 2 * u, b * u)
        drawRect(Paper.Sheet, at, area)
        if (i % 2 == 0) hatch(at, area, 3.5f * density, Paper.Ash) else drawRect(Paper.Ink, at, Size(area.width * 0.3f, area.height))
        drawRect(Paper.Ink, at, area, style = thin)
    }
    drawLine(Paper.Ink, Offset(0f, ground), Offset(w, ground), 1.8f * density)
    for (x in intArrayOf(-160, -90, -50, -24, 0, 24, 50, 90, 160)) drawLine(Paper.Ink, Offset(cx + x * u * 0.12f, ground), Offset(cx + x * u, h), density * 0.8f)
    for (g in intArrayOf(71, 79, 91)) drawLine(Paper.Ink, Offset(0f, g * u), Offset(w, g * u), density * 0.8f)
}

/** Fills its box; the scene keeps its proportions from the top. */
@Composable
fun CoverScene(seed: String, modifier: Modifier = Modifier, frame: Boolean = true) {
    val s = remember(seed) { Scene(seed) }
    Canvas(modifier) {
        clipRect { paint(s, size.height / 100f, size.width, size.height) }
        if (frame) drawRect(Paper.Ink, style = Stroke(1.6f * density))
    }
}
