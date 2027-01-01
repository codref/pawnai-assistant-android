package com.pawnai.reader.core

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A page as the PDF engine reads it: its characters in the file's order, each with its box (left, top, right, bottom),
 * in points from the page's upper left corner. The engine adds blanks between words and `\r\n` after lines.
 */
class PdfPage(val width: Float, val height: Float, val chars: IntArray, val boxes: FloatArray)

/** A printed line: display chars [start, end) of [block], and where each of them stands on the page. */
class PdfLine(val block: Int, val start: Int, val end: Int, val box: Box, val baseline: Float, private val lefts: FloatArray, private val rights: FloatArray) {
    /** The display char under [x]; [end] right of the last one. */
    fun charAt(x: Float): Int {
        for (i in lefts.indices) if (x < (lefts[i] + rights[i]) / 2) return start + i
        return end
    }

    /** Left and right of display chars [from, to). */
    fun span(from: Int, to: Int): Pair<Float, Float> {
        val a = (from - start).coerceIn(0, lefts.size - 1)
        val b = (to - 1 - start).coerceIn(a, lefts.size - 1)
        return lefts[a] to rights[b]
    }
}

/**
 * Some pages of a PDF as text. The printed page and the text view are two ways to look at it: both count in
 * [article], so a mark made in one is found in the other.
 */
class PdfText private constructor(val article: Article, val markdown: String, /** Per page. */ val lines: List<List<PdfLine>>, /** Where each page starts in the article. */ val starts: List<Int>) {

    companion object {
        fun of(pages: List<PdfPage>): PdfText {
            val all = pages.mapIndexed { n, p -> Reader(p, n).lines() }
            val body = bodySize(all)
            val kept = withoutHeads(pages, all, body)
            val blocks = kept.flatMap { Blocks(it, body).build() }
            val markdown = blocks.joinToString("\n\n") { it.markdown(body) }
            val article = Article.parse(markdown)
            return place(article, blocks, markdown, pages.size, kept)
        }

        /** The size most of the text is set in. */
        private fun bodySize(all: List<List<Line>>): Float =
            all.flatten().groupBy { (it.size * 2).toInt() }.maxByOrNull { (_, l) -> l.sumOf { it.text.length } }?.value?.map { it.size }?.average()?.toFloat() ?: 10f

        /** Drops page numbers, and what stands at the head or foot of page after page. */
        private fun withoutHeads(pages: List<PdfPage>, all: List<List<Line>>, body: Float): List<List<Line>> {
            fun outer(p: Int): List<Line> {
                val h = pages[p].height
                val by = all[p].sortedBy { it.box.top }
                return (by.take(3).filter { it.box.bottom < h * 0.13f } + by.takeLast(3).filter { it.box.top > h * 0.87f }).distinct()
            }
            fun shape(l: Line) = l.text.toString().lowercase().replace(DIGITS, "#").replace(Regex("[^\\p{L}#]"), "")
            val outers = pages.indices.map(::outer)
            val seen = outers.flatMap { o -> o.map(::shape).distinct() }.groupingBy { it }.eachCount()
            val often = if (pages.size >= 6) 3 else 2
            return all.mapIndexed { p, lines ->
                val drop = outers[p].filter { l -> NUMBER.matches(l.text.trim()) || (l.size < body * 1.18f && (seen[shape(l)] ?: 0) >= often) }.toSet()
                lines.filter { it !in drop }
            }
        }

        /** Finds every char of the article on its page. The words are the same; blanks and line breaks are not. */
        private fun place(article: Article, blocks: List<Built>, markdown: String, pages: Int, kept: List<List<Line>>): PdfText {
            val from = ArrayList<Glyph>()
            for (b in blocks) for (g in b.glyphs) if (g != null) from += g
            val out = HashMap<Line, PdfLine>()
            var at = 0
            val starts = IntArray(pages) { -1 }
            article.blocks.forEachIndexed { n, b ->
                val here = arrayOfNulls<Glyph>(b.text.length)
                for (i in b.text.indices) {
                    if (isSpace(b.text[i])) continue
                    val hit = (at until min(at + LOOK_AHEAD, from.size)).firstOrNull { from[it].char == b.text[i] } ?: continue
                    here[i] = from[hit]
                    at = hit + 1
                }
                var i = 0
                while (i < here.size) {
                    val line = here[i]?.line
                    if (line == null) { i++; continue }
                    var end = i + 1
                    for (j in i + 1 until here.size) { val l = here[j]?.line; if (l === line) end = j + 1 else if (l != null) break }
                    if (line !in out) out[line] = line(n, i, end, line, here)
                    if (starts[line.page] < 0) starts[line.page] = b.root[i]
                    i = end
                }
            }
            // An empty page starts where the next one does.
            var next = article.text.length
            for (p in starts.indices.reversed()) if (starts[p] < 0) starts[p] = next else next = starts[p]
            return PdfText(article, markdown, kept.map { l -> l.mapNotNull(out::get) }, starts.toList())
        }

        private fun line(block: Int, start: Int, end: Int, l: Line, here: Array<Glyph?>): PdfLine {
            val n = end - start
            val lefts = FloatArray(n)
            val rights = FloatArray(n)
            var x = l.box.left
            for (i in 0 until n) {
                val g = here[start + i]
                if (g != null) { lefts[i] = g.left; rights[i] = g.right; x = g.right }
                else {
                    val next = (i + 1 until n).firstNotNullOfOrNull { here[start + it]?.left } ?: x
                    lefts[i] = x; rights[i] = max(x, next)
                }
            }
            return PdfLine(block, start, end, l.box, l.baseline, lefts, rights)
        }

        private const val LOOK_AHEAD = 40
        private val DIGITS = Regex("\\d+")
        private val NUMBER = Regex("[-–—\\[(|. ]*(\\d{1,4}|[ivxlcIVXLC]{1,7})[-–—\\]).| ]*")
    }
}

/** A letter as it stands in the text. A ligature is several of them in one place. */
private class Glyph(val char: Char, val left: Float, val right: Float, val line: Line)

private class Line(val page: Int) {
    val text = StringBuilder()
    /** One per char of [text]; null for a blank. */
    val glyphs = ArrayList<Glyph?>()
    var box = Box(0f, 0f, 0f, 0f)
    var baseline = 0f
    var size = 0f
}

/** Takes one page apart into lines, in the order they are read. */
private class Reader(private val p: PdfPage, private val page: Int) {
    private class Run { val at = ArrayList<Int>(); val blank = HashSet<Int>(); var left = 0f; var top = 0f; var right = 0f; var bottom = 0f }

    fun lines(): List<Line> = ordered(runs().map(::line).filter { it.text.isNotBlank() })

    /** About the size most letters of the page are set in. */
    private val em: Float = p.chars.indices.filter { p.chars[it] > 32 }.map { p.boxes[it * 4 + 3] - p.boxes[it * 4 + 1] }.filter { it > 0.5f }.sorted().let { if (it.isEmpty()) 10f else it[it.size / 2] * 1.9f }

    private fun runs(): List<Run> {
        val out = ArrayList<Run>()
        var run: Run? = null
        var blank = false
        var broke = false
        for (i in p.chars.indices) {
            val c = p.chars[i]
            if (c == 13 || c == 10) { broke = true; continue }
            if (c == 0 || c == 9 || (c <= 0xFFFF && isSpace(c.toChar()))) { blank = true; continue }
            val l = p.boxes[i * 4]; val t = p.boxes[i * 4 + 1]; val r = p.boxes[i * 4 + 2]; val b = p.boxes[i * 4 + 3]
            // Text set outside the page, or hidden in a point.
            if (r < 0 || b < 0 || l > p.width || t > p.height) continue
            val now = run
            val h = max(b - t, 1f)
            val goes = now != null && run {
                val tall = max(now.bottom - now.top, 1f)
                val shared = min(b, now.bottom) - max(t, now.top)
                // Marks like a full stop are small, but they stand within the line.
                val beside = shared >= 0.35f * min(h, tall) || (h < tall * 0.5f && t > now.top - tall * 0.3f && b < now.bottom + tall * 0.5f) ||
                    (now.at.size <= 2 && tall < h * 0.7f && now.top > t - h && now.bottom < b + h * 0.3f) // a quote opens the line
                // The big first letter of a chapter stands beside several lines.
                val initial = now.at.size == 1 && tall > 2.2f * h && Character.isLetter(c)
                beside && !initial && l - now.right < max(1.5f * max(tall, h), 1.2f * em) && l > now.right - (if (broke) 0.4f else 1.2f) * tall && !(broke && shared < 0.6f * min(h, tall))
            }
            if (!goes) { run = Run().apply { left = l; top = t; right = r; bottom = b }.also { out += it } }
            else {
                if (blank || broke || l - now!!.right > (if (p.chars[now.at.last()].toChar() in ",.;:!?" && Character.isLetter(c)) 0.15f else 0.28f) * max(now.bottom - now.top, h)) run!!.blank += run!!.at.size
                run!!.apply { left = min(left, l); top = min(top, t); right = max(right, r); bottom = max(bottom, b) }
            }
            run!!.at += i
            blank = false; broke = false
        }
        return out
    }

    private fun line(r: Run): Line {
        val out = Line(page)
        val sizes = ArrayList<Float>()
        val bases = ArrayList<Float>()
        r.at.forEachIndexed { n, i ->
            val c = p.chars[i]
            val l = p.boxes[i * 4]; val t = p.boxes[i * 4 + 1]; val right = p.boxes[i * 4 + 2]; val b = p.boxes[i * 4 + 3]
            if (n in r.blank) { out.text.append(' '); out.glyphs.add(null) }
            // The engine marks the hyphen of a broken word with a sign of its own.
            val s = when { c == 2 || c == 0xAD || c == 0xFFFE -> "\u00AD"; c in 0xFB00..0xFB06 -> Normalizer.normalize(c.toChar().toString(), Normalizer.Form.NFKC); c < 32 || c in 0xD800..0xDFFF || c > 0xFFFF || c == 0xFFFD -> ""; else -> c.toChar().toString() }
            s.forEachIndexed { k, ch ->
                out.text.append(ch)
                out.glyphs.add(Glyph(ch, l + (right - l) * k / s.length, l + (right - l) * (k + 1) / s.length, out))
            }
            val ch = c.toChar()
            when {
                ch in TALL || ch.isUpperCase() || ch.isDigit() -> { sizes += (b - t) / 0.7f; bases += b }
                ch in SMALL -> { sizes += (b - t) / 0.49f; bases += b }
            }
        }
        out.box = Box(r.left, r.top, r.right, r.bottom)
        out.baseline = if (bases.isEmpty()) r.bottom - (r.bottom - r.top) * 0.2f else bases.sorted()[bases.size / 2]
        out.size = if (sizes.isEmpty()) r.bottom - r.top else sizes.sorted()[sizes.size / 2]
        // As tall as a line is, whatever letters it happens to have.
        out.box = Box(r.left, min(r.top, out.baseline - out.size * 0.78f), r.right, max(r.bottom, out.baseline + out.size * 0.24f))
        return out
    }

    /** Some files hold two columns line by line, across the page: those are taken apart. Everything else is in order. */
    private fun ordered(all: List<Line>): List<Line> {
        val gaps = all.zipWithNext().filter { (a, b) -> abs(a.baseline - b.baseline) < 0.35f * a.size && b.box.left > a.box.right }
        if (gaps.size < 5 || gaps.size * 2.6f < all.size) return all
        val mid = gaps.map { (a, b) -> (a.box.right + b.box.left) / 2 }.sorted()[gaps.size / 2]
        if (gaps.count { (a, b) -> a.box.right <= mid && b.box.left >= mid } < gaps.size * 0.8f) return all
        val left = all.filter { it.box.right <= mid }
        val right = all.filter { it.box.left >= mid }
        // A table has gaps as well, but its cells do not fill their columns.
        fun full(l: List<Line>) = l.isNotEmpty() && l.map { it.box.width }.sorted()[l.size / 2] > 0.7f * (l.maxOf { it.box.right } - l.minOf { it.box.left })
        if (!full(left) || !full(right)) return all
        val out = ArrayList<Line>()
        val a = ArrayList<Line>()
        val b = ArrayList<Line>()
        for (l in all) when {
            l.box.right <= mid -> a += l
            l.box.left >= mid -> b += l
            else -> { out += a; out += b; a.clear(); b.clear(); out += l } // across both: a title, a figure's caption
        }
        return out + a + b
    }

    private companion object {
        const val TALL = "bdfhklß"
        const val SMALL = "aceimnorsuvwxz"
    }
}

/** A paragraph or heading. */
private class Built(val text: String, val glyphs: List<Glyph?>, val size: Float) {
    fun markdown(body: Float): String {
        val s = HtmlToMarkdown.plain(text)
        val k = size / body
        return if (k < 1.18f || text.length > 200) s else (if (k >= 1.7f) "# " else if (k >= 1.35f) "## " else "### ") + s
    }
}

/** Lines of a page → paragraphs. */
private class Blocks(private val lines: List<Line>, private val body: Float) {
    /** From one line to the next, where text runs on. */
    private val pitch: Float = lines.zipWithNext().map { (a, b) -> b.baseline - a.baseline }.filter { it > body * 0.8f && it < body * 2.6f }.sorted().let { if (it.isEmpty()) body * 1.3f else it[it.size / 2] }
    private val left = HashMap<Line, Float>()
    private val right = HashMap<Line, Float>()

    init {
        for (l in lines) {
            // The column a line is in: what stands above and below it.
            val beside = lines.filter { min(it.box.right, l.box.right) - max(it.box.left, l.box.left) > 0.5f * min(it.box.width, l.box.width) && it.box.width < l.box.width * 1.6f + body * 12 }
            left[l] = beside.map { it.box.left }.sorted().let { it[it.size / 4] }
            right[l] = beside.map { it.box.right }.sorted().let { it[(it.size * 3) / 4] }
        }
    }

    fun build(): List<Built> {
        val out = ArrayList<Built>()
        var now = ArrayList<Line>()
        for (l in lines) {
            if (now.isNotEmpty() && breaks(now, l)) { out += join(now); now = ArrayList() }
            now += l
        }
        if (now.isNotEmpty()) out += join(now)
        return out.filter { it.text.isNotBlank() }
    }

    private fun initial(l: Line) = l.text.length <= 2 && l.text[0].isLetter() && l.size > body * 1.8f

    private fun breaks(block: List<Line>, n: Line): Boolean {
        val p = block.last()
        if (abs(n.baseline - p.baseline) < 0.35f * min(n.size, p.size) && n.box.left >= p.box.right) return false // a cell of the same row
        if (block.size == 1 && initial(p) && n.box.top < p.box.bottom) return false // the big first letter of a chapter
        val k = n.size / p.size
        if (k > 1.16f || k < 0.86f) return true
        val ended = p.text.trimEnd().lastOrNull()?.let { it in ENDS } == true
        val width = max(right[p]!! - left[p]!!, 1f)
        val short = right[p]!! - p.box.right
        val indent = n.box.left - left[n]!!
        if (BULLET.containsMatchIn(n.text) && (ended || short > 0.12f * width || BULLET.containsMatchIn(block.first().text))) return true
        val step = n.baseline - p.baseline
        if (step < -p.size) return ended && (indent > 0.6f * n.size || short > 0.12f * width) // the next column goes on
        if (step > pitch * 1.4f && step > 1.35f * p.size) return true
        if (ended && (indent > 0.6f * n.size && p.box.left - left[p]!! < indent - 0.4f * n.size || short > 0.12f * width)) return true
        return short > 0.4f * width && !n.text[0].isLowerCase()
    }

    private fun join(all: List<Line>): Built {
        val text = StringBuilder()
        val glyphs = ArrayList<Glyph?>()
        for ((i, l) in all.withIndex()) {
            var s = l.text.length
            val next = all.getOrNull(i + 1)
            var glue = i == 0 && next != null && initial(l) && l.text.length == 1
            val c = l.text.lastOrNull()
            if (next != null && (c == '-' || c == '\u00AD' || c == '\u2010') && s > 1 && l.text[s - 2].isLetter() && next.text[0].let { it.isLetter() && (c == '\u00AD' || it.isLowerCase()) }) { s--; glue = true }
            for (k in 0 until s) {
                val ch = l.text[k]
                if (ch == '\u00AD') { if (k == l.text.length - 1) { text.append('-'); glyphs += l.glyphs[k]?.let { Glyph('-', it.left, it.right, l) } }; continue }
                text.append(ch); glyphs += l.glyphs[k]
            }
            if (next != null && !glue) { text.append(' '); glyphs += null }
        }
        return Built(text.toString(), glyphs, all.maxByOrNull { it.text.length }!!.size)
    }

    private companion object {
        const val ENDS = ".!?:;”\"»)’"
        val BULLET = Regex("^([•▪‣◦●○■–—*]|\\(?\\d{1,2}[.)]|\\(?[a-z]\\)) ")
    }
}
