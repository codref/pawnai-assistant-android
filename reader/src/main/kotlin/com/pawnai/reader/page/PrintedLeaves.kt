package com.pawnai.reader.page

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.pawnai.reader.core.Box
import com.pawnai.reader.core.PageLine
import com.pawnai.reader.core.PdfText
import com.pawnai.reader.core.Printed
import com.pawnai.reader.library.OpenBook
import com.pawnai.reader.library.PdfLink
import kotlin.math.max
import kotlin.math.min

/**
 * The pages of a PDF as they were printed, without their empty borders, moved aside so that what is left of the
 * panel is one margin to write in. A page has to be [prepare]d before it can be shown.
 */
class PrintedLeaves(private val book: OpenBook, val text: PdfText, /** The part's first page in the file. */ val first: Int, private val width: Int, private val height: Int, private val d: Float, private val marginRight: Boolean) : Leaves {
    private class Leaf(val picture: Bitmap, val geometry: Geometry, val printed: Printed, val links: List<PdfLink>)

    private val leaves = object : LinkedHashMap<Int, Leaf>(4, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Leaf>) = size > 3
    }
    private var common: Box? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tick = Paint().apply { color = 0xFF888888.toInt(); style = Paint.Style.STROKE }

    override val article get() = text.article
    override val count get() = text.lines.size
    /** No text at all: then a place is a page. */
    val scan: Boolean = article.text.isBlank()
    override val total: Int get() = if (scan) count else article.text.length
    override fun offset(page: Int) = if (scan) page else text.starts[page]
    override fun pageOf(offset: Int) = (if (scan) offset else text.starts.indexOfLast { it <= offset }).coerceIn(0, count - 1)

    private fun leaf(page: Int): Leaf? = synchronized(leaves) { leaves[page] }
    fun ready(page: Int) = leaf(page) != null

    suspend fun prepare(page: Int) {
        if (page !in 0 until count || ready(page)) return
        book.pdf { _, source ->
            val (w, h) = source.size(first + page)
            // The same cut for every page, so that the text does not jump from one to the next.
            val part = common ?: (0 until count step max(1, count / 4)).take(5).map { source.inked(first + it) }.reduce(Box::join).also { common = it }
            val cut = part.join(source.inked(first + page)).grown(5f).let { Box(max(0f, it.left), max(0f, it.top), min(w, it.right), min(h, it.bottom)) }
                .let { if (it.width < w * 0.4f || it.height < h * 0.1f) Box(0f, 0f, w, h) else it }
            val edge = 10 * d
            val pad = 8 * d
            val scale = min((width - 3 * edge - LEAST * d) / cut.width, (height - 2 * pad) / cut.height).coerceAtMost(2.4f * d)
            val wide = cut.width * scale
            val margin = width - 3 * edge - wide
            val left = if (marginRight) edge else width - edge - wide
            val bmp = Bitmap.createBitmap(wide.toInt().coerceAtLeast(1), (cut.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            source.draw(first + page, bmp, cut.left, cut.top, scale)
            val g = Geometry(width, height, d, pad, left, wide.toInt(), if (marginRight) left + wide + edge else edge, margin, marginRight)
            val leaf = Leaf(bmp, g, Printed(first + page, (left - cut.left * scale) / d, (pad - cut.top * scale) / d, scale / d), source.links(first + page))
            synchronized(leaves) { leaves[page] = leaf }
        }
    }

    override fun geometry(page: Int): Geometry = leaf(page)?.geometry ?: Geometry(width, height, d, 8 * d, 10 * d, width / 2, width * 0.7f, width * 0.2f, true)
    override fun printed(page: Int): Printed? = leaf(page)?.printed

    override fun lines(page: Int): List<PageLine> {
        val p = printed(page) ?: return emptyList()
        return text.lines[page].map { l ->
            PageLine(
                l.block, l.start, l.end, Box(p.x + l.box.left * p.scale, p.y + l.box.top * p.scale, p.x + l.box.right * p.scale, p.y + l.box.bottom * p.scale),
                p.y + l.baseline * p.scale,
            ) { x -> l.charAt((x - p.x) / p.scale) }
        }
    }

    override fun span(page: Int, line: PageLine, from: Int, to: Int): Pair<Float, Float> {
        val p = printed(page)!!
        val (a, b) = text.lines[page].first { it.block == line.block && it.start == line.start }.span(from, to)
        return (p.x + a * p.scale) * d to (p.x + b * p.scale) * d
    }

    override fun link(page: Int, x: Float, y: Float): String? {
        val leaf = leaf(page) ?: return null
        val px = (x / d - leaf.printed.x) / leaf.printed.scale
        val py = (y / d - leaf.printed.y) / leaf.printed.scale
        return leaf.links.firstOrNull { it.box.grown(2f).touches(Box(px, py, px, py)) }?.href
    }

    fun paint(page: Int, c: Canvas) {
        val leaf = leaf(page) ?: return
        val g = leaf.geometry
        c.drawBitmap(leaf.picture, g.textLeft, g.pad, paint)
        // Where the page ends and the margin begins: corner marks, as on a sheet that is still to be cut.
        val x = if (g.marginRight) g.textLeft + g.textWidth + 4 * d else g.textLeft - 4 * d
        val out = if (g.marginRight) 1 else -1
        val low = g.pad + leaf.picture.height
        tick.strokeWidth = d
        for ((y, way) in listOf(g.pad to 1, low to -1)) { c.drawLine(x, y, x, y + way * 14 * d, tick); c.drawLine(x, y, x + out * 8 * d, y, tick) }
    }

    private companion object {
        /** The least margin, in dp: room for the sign of a note. */
        const val LEAST = 26f
    }
}
