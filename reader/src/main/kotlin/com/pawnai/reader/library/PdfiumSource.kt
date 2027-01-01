package com.pawnai.reader.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import com.pawnai.reader.core.Box
import com.pawnai.reader.core.PdfBook
import com.pawnai.reader.core.PdfEntry
import com.pawnai.reader.core.PdfPage
import com.pawnai.reader.core.PdfSource
import com.pawnai.reader.core.UnreadableBook
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfPasswordException
import io.legere.pdfiumandroid.PdfiumCore
import java.io.File
import java.io.IOException

/** A place on a page that leads somewhere, in points from the page's upper left corner. */
class PdfLink(val box: Box, val href: String)

/** A PDF through PDFium: letters with their places, links, and pictures of the pages. */
class PdfiumSource(context: Context, file: File) : PdfSource {
    private val doc: PdfDocument

    init {
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        doc = try {
            PdfiumCore(context).newDocument(fd)
        } catch (e: PdfPasswordException) {
            fd.close()
            throw UnreadableBook("This PDF is locked with a password. Only an unlocked copy can be read here.")
        } catch (e: IOException) {
            fd.close()
            throw e
        }
    }

    override val pages: Int = doc.getPageCount()
    override val title: String get() = doc.getDocumentMeta().title.orEmpty()
    override val author: String get() = doc.getDocumentMeta().author.orEmpty()
    override val outline: List<PdfEntry> get() = buildList {
        fun add(all: List<PdfDocument.Bookmark>, level: Int) {
            if (level < 7) for (b in all) { add(PdfEntry(b.title.orEmpty(), level, b.pageIdx.toInt())); add(b.children, level + 1) }
        }
        add(doc.getTableOfContents(), 1)
    }

    /** From the file's own measure to points from the upper left corner, whatever its box and rotation. */
    private class Map(p: io.legere.pdfiumandroid.PdfPage) {
        val width = p.getPageWidthPoint().toFloat()
        val height = p.getPageHeightPoint().toFloat()
        private val o: FloatArray
        private val x: FloatArray
        private val y: FloatArray

        init {
            fun at(px: Double, py: Double) = p.mapPageCoordsToDevice(0, 0, (width * FINE).toInt(), (height * FINE).toInt(), 0, px, py).let { floatArrayOf(it.x / FINE, it.y / FINE) }
            o = at(0.0, 0.0)
            x = at(1000.0, 0.0).let { floatArrayOf((it[0] - o[0]) / 1000, (it[1] - o[1]) / 1000) }
            y = at(0.0, 1000.0).let { floatArrayOf((it[0] - o[0]) / 1000, (it[1] - o[1]) / 1000) }
        }

        fun box(r: RectF): Box {
            val x0 = o[0] + r.left * x[0] + r.top * y[0]; val y0 = o[1] + r.left * x[1] + r.top * y[1]
            val x1 = o[0] + r.right * x[0] + r.bottom * y[0]; val y1 = o[1] + r.right * x[1] + r.bottom * y[1]
            return Box(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
        }

        private companion object { const val FINE = 50f }
    }

    override fun page(i: Int): PdfPage = doc.openPage(i).use { p ->
        val map = Map(p)
        p.openTextPage().use { t ->
            val n = t.textPageCountChars().coerceIn(0, MOST_CHARS)
            val chars = IntArray(n)
            val boxes = FloatArray(n * 4)
            for (k in 0 until n) {
                chars[k] = t.textPageGetUnicode(k).code
                if (chars[k] == 13 || chars[k] == 10 || chars[k] == 32) continue
                val b = t.textPageGetCharBox(k)?.let(map::box) ?: continue
                boxes[k * 4] = b.left; boxes[k * 4 + 1] = b.top; boxes[k * 4 + 2] = b.right; boxes[k * 4 + 3] = b.bottom
            }
            PdfPage(map.width, map.height, chars, boxes)
        }
    }

    fun size(i: Int): Pair<Float, Float> = doc.openPage(i).use { it.getPageWidthPoint().toFloat().coerceAtLeast(1f) to it.getPageHeightPoint().toFloat().coerceAtLeast(1f) }

    fun links(i: Int): List<PdfLink> = doc.openPage(i).use { p ->
        val map = Map(p)
        p.getPageLinks().mapNotNull { l ->
            val href = l.uri?.takeIf { it.startsWith("http") } ?: l.destPageIdx?.takeIf { it in 0 until pages }?.let { PdfBook.SCHEME + it }
            href?.let { PdfLink(map.box(l.bounds), it) }
        }
    }

    /** The part of the page from ([left], [top]) on, at [scale] px per point, as large as [into]. */
    fun draw(i: Int, into: Bitmap, left: Float, top: Float, scale: Float) = doc.openPage(i).use { p ->
        into.eraseColor(Color.WHITE)
        p.renderPageBitmap(into, (-left * scale).toInt(), (-top * scale).toInt(), (p.getPageWidthPoint() * scale).toInt(), (p.getPageHeightPoint() * scale).toInt(), renderAnnot = true)
    }

    /** Where the page is not white, in points; all of it when nothing stands out. */
    fun inked(i: Int): Box {
        val (w, h) = size(i)
        val scale = THUMB / w
        val b = Bitmap.createBitmap(THUMB.toInt(), (h * scale).toInt().coerceIn(1, 1200), Bitmap.Config.ARGB_8888)
        draw(i, b, 0f, 0f, scale)
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        var l = b.width; var t = b.height; var r = -1; var low = -1
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val c = px[y * b.width + x]
            if (Color.green(c) + Color.red(c) + Color.blue(c) > 700) continue
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > low) low = y
        }
        b.recycle()
        return if (r < 0) Box(0f, 0f, w, h) else Box(l / scale, t / scale, (r + 1) / scale, (low + 1) / scale)
    }

    override fun close() = doc.close()

    private companion object {
        const val THUMB = 160f
        /** A page of more letters than this is a map or a drawing. */
        const val MOST_CHARS = 40_000
    }
}
