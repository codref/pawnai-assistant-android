package com.pawnai.reader.page

import android.content.Context
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import com.pawnai.reader.R
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.Block
import com.pawnai.reader.core.Box
import com.pawnai.reader.core.Epub
import com.pawnai.reader.core.Kind
import com.pawnai.reader.core.Page
import com.pawnai.reader.core.PageLine
import com.pawnai.reader.core.Paginator
import com.pawnai.reader.core.Printed
import com.pawnai.reader.core.Row
import com.pawnai.reader.core.Style
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How the user reads: kept per device. */
data class PageStyle(val size: Float = 16.5f, val mono: Boolean = false, val marginRight: Boolean = true, val margin: Float = 190f)

class Fonts(context: Context) {
    val read: Typeface = context.resources.getFont(R.font.literata)
    val readItalic: Typeface = context.resources.getFont(R.font.literata_italic)
    val mono: Typeface = context.resources.getFont(R.font.jetbrains_mono)
    val display: Typeface = context.resources.getFont(R.font.orbitron)
    val sign: Typeface = context.resources.getFont(R.font.share_tech_mono)
}

/** The page in pixels: text column and writing margin. */
class Geometry(
    val width: Int, val height: Int, val density: Float, val pad: Float,
    val textLeft: Float, val textWidth: Int, val marginLeft: Float, val marginWidth: Float, val marginRight: Boolean,
) {
    val textHeight = height - 2 * pad

    companion object {
        operator fun invoke(width: Int, height: Int, density: Float, style: PageStyle): Geometry {
            val outer = 26 * density
            val gutter = 18 * density
            val edge = 12 * density
            val margin = style.margin * density
            val text = (width - outer - gutter - margin - edge).toInt()
            return Geometry(
                width, height, density, 18 * density, if (style.marginRight) outer else edge + margin + gutter, text,
                if (style.marginRight) outer + text + gutter else edge, margin, style.marginRight,
            )
        }
    }
}

/** What the page view shows: an article set for this screen, or the pages of a PDF as they were printed. */
interface Leaves {
    val article: Article
    val count: Int
    fun geometry(page: Int): Geometry
    /** Where a page starts in the article, and the page that shows a place of it. */
    fun offset(page: Int): Int
    fun pageOf(offset: Int): Int
    /** How long it is, in what [offset] counts. */
    val total: Int get() = article.text.length
    /** The lines of a page in dp, for the pen. */
    fun lines(page: Int): List<PageLine>
    /** Left and right of display chars [from, to) of a line, in px. */
    fun span(page: Int, line: PageLine, from: Int, to: Int): Pair<Float, Float>
    fun printed(page: Int): Printed? = null
    /** Where a tap at a place in px leads. */
    fun link(page: Int, x: Float, y: Float): String? = null
}

/** A laid out article: a layout per text block, and the pages. */
class Laid(override val article: Article, val geometry: Geometry, val style: PageStyle, val layouts: List<StaticLayout?>, val indents: List<Float>, val pages: List<Page>) : Leaves {
    override val count get() = pages.size
    override fun geometry(page: Int) = geometry
    fun left(block: Int) = geometry.textLeft + indents[block]

    override fun offset(page: Int): Int = pages[page].rows.firstOrNull { article.blocks[it.row.block].root.isNotEmpty() }?.row
        ?.let { article.blocks[it.block].root.getOrElse(it.start) { 0 } } ?: if (page == 0) 0 else offset(page - 1)
    override fun pageOf(offset: Int) = Paginator.pageOf(pages, article, offset)

    override fun lines(page: Int): List<PageLine> {
        val d = geometry.density
        val out = ArrayList<PageLine>()
        for (r in pages[page].rows) {
            val lay = layouts[r.row.block]
            val b = article.blocks[r.row.block]
            if (lay == null || b.kind == Kind.IMAGE || b.text.isEmpty()) continue
            val n = lay.getLineForOffset(r.row.start)
            val left = left(r.row.block)
            val top = geometry.pad + r.top
            var end = r.row.end
            while (end > r.row.start && b.text[end - 1].isWhitespace()) end--
            if (end == r.row.start) continue
            out += PageLine(
                r.row.block, r.row.start, end,
                Box((left + lay.getLineLeft(n)) / d, top / d, (left + lay.getLineRight(n)) / d, (top + r.row.height) / d),
                (top + lay.getLineBaseline(n) - lay.getLineTop(n)) / d,
            ) { x -> lay.getOffsetForHorizontal(n, x * d - left).coerceIn(r.row.start, end) }
        }
        return out
    }

    override fun span(page: Int, line: PageLine, from: Int, to: Int): Pair<Float, Float> {
        val lay = layouts[line.block]!!
        val left = left(line.block)
        val x0 = left + lay.getPrimaryHorizontal(from)
        val x1 = if (to >= line.end) line.box.right * geometry.density else left + lay.getPrimaryHorizontal(to)
        return min(x0, x1) to max(x0, x1)
    }

    override fun link(page: Int, x: Float, y: Float): String? {
        val d = geometry.density
        val on = lines(page).firstOrNull { y / d in it.box.top..it.box.bottom } ?: return null
        // A footnote's number is smaller than a finger: the nearest link within reach counts.
        return article.blocks[on.block].spans.filter { it.style == Style.LINK && (it.href.startsWith("http") || it.href.startsWith(Epub.SCHEME)) && it.start < on.end && on.start < it.end }
            .map { s -> s.href to span(page, on, max(s.start, on.start), min(s.end, on.end)).let { (l, r) -> max(0f, max(l - x, x - r)) } }
            .filter { it.second < REACH * d }.minByOrNull { it.second }?.first
    }

    private companion object { const val REACH = 14f }
}

class Typesetter(private val fonts: Fonts) {

    /** [picture] gives a picture's size, or null when it is not on this device. */
    fun lay(article: Article, g: Geometry, style: PageStyle, lang: String, picture: (String) -> Pair<Int, Int>?): Laid {
        val em = style.size * g.density
        val locale = runCatching { Locale.forLanguageTag(lang) }.getOrNull()?.takeIf { it.language.isNotEmpty() } ?: Locale.ENGLISH
        val layouts = ArrayList<StaticLayout?>()
        val indents = ArrayList<Float>()
        val rows = ArrayList<Row>()
        article.blocks.forEachIndexed { i, b ->
            val indent = b.indent * em * 1.3f + b.quote * em * 1.1f + if (b.kind == Kind.CODE) em * 0.7f else 0f
            indents += indent
            val width = (g.textWidth - indent).toInt().coerceAtLeast((6 * em).toInt())
            val gap = when {
                b.kind == Kind.HEADING -> em * (if (b.level <= 2) 1.5f else 1.1f)
                b.kind == Kind.ROW && article.blocks.getOrNull(i - 1)?.kind == Kind.ROW -> em * 0.25f
                b.indent > 0 && b.marker.isNotEmpty() -> em * 0.35f
                else -> em * 0.75f
            }
            when (b.kind) {
                Kind.IMAGE -> {
                    layouts += if (b.alt.isBlank()) null else layout(b.alt, paint(fonts.mono, em * 0.68f, locale), width, 1.05f)
                    val size = picture(b.src)
                    val h = if (size == null) em * 3.2f else min(size.second * min(width.toFloat() / size.first, 1.6f), g.textHeight * 0.72f)
                    rows += Row(i, 0, 0, (h + (layouts.last()?.height ?: 0) + em * 0.3f).coerceAtMost(g.textHeight), gap)
                }
                Kind.RULE -> { layouts += null; rows += Row(i, 0, 0, em * 1.1f, gap) }
                else -> {
                    val l = layout(styled(b, style, em), base(b, style, em, locale), width, if (b.kind == Kind.CODE || b.kind == Kind.ROW) 1.08f else if (b.kind == Kind.HEADING) 1.05f else 1.16f)
                    layouts += l
                    for (n in 0 until l.lineCount) rows += Row(
                        i, l.getLineStart(n), l.getLineEnd(n), (l.getLineBottom(n) - l.getLineTop(n)).toFloat(), if (n == 0) gap else 0f,
                        keepWithNext = b.kind == Kind.HEADING,
                    )
                }
            }
        }
        return Laid(article, g, style, layouts, indents, Paginator.paginate(rows, g.textHeight))
    }

    private fun layout(text: CharSequence, paint: TextPaint, width: Int, spacing: Float): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
            .setLineSpacing(0f, spacing).setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL).build()

    private fun paint(face: Typeface, size: Float, locale: Locale, weight: Int = 0) = TextPaint(TextPaint.ANTI_ALIAS_FLAG or TextPaint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face; textSize = size; textLocale = locale; color = BLACK
        if (weight > 0) fontVariationSettings = "'wght' $weight"
    }

    private fun base(b: Block, style: PageStyle, em: Float, locale: Locale): TextPaint = when (b.kind) {
        Kind.HEADING -> if (b.level <= 2) paint(fonts.display, em * (if (b.level == 1) 1.3f else 1.1f), locale, 700) else paint(fonts.mono, em, locale, 700)
        Kind.CODE, Kind.ROW -> paint(fonts.mono, em * 0.76f, locale, 450)
        else -> if (style.mono) paint(fonts.mono, em * 0.88f, locale, 420) else paint(fonts.read, em, locale, READ_WEIGHT)
    }

    private fun styled(b: Block, style: PageStyle, em: Float): CharSequence {
        if (b.spans.isEmpty()) return b.text
        val out = SpannableString(b.text)
        val cuts = b.spans.flatMap { listOf(it.start, it.end) }.toSortedSet().toList()
        for ((from, to) in cuts.zipWithNext()) {
            val on = b.spans.filter { it.start <= from && it.end >= to }.map { it.style }.toSet()
            if (on.isNotEmpty()) out.setSpan(Look(on, b.kind, style.mono, em), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    /** One span per run with all its styles: with a variable font, the last setting would wipe the others. */
    private inner class Look(private val on: Set<Style>, private val kind: Kind, private val mono: Boolean, private val em: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) = apply(p)
        override fun updateDrawState(p: TextPaint) {
            apply(p)
            p.isUnderlineText = Style.LINK in on
            p.isStrikeThruText = Style.STRIKE in on
        }

        private fun apply(p: TextPaint) {
            val bold = Style.BOLD in on
            when {
                kind == Kind.HEADING -> return
                Style.CODE in on && !mono && kind == Kind.TEXT -> { p.typeface = fonts.mono; p.textSize = em * 0.84f; p.fontVariationSettings = "'wght' ${if (bold) 700 else 480}" }
                Style.ITALIC in on && !mono && kind == Kind.TEXT -> { p.typeface = fonts.readItalic; p.fontVariationSettings = "'wght' ${if (bold) 760 else READ_WEIGHT}" }
                bold -> p.fontVariationSettings = "'wght' 760"
                Style.ITALIC in on -> p.textSkewX = -0.2f
            }
            if (Style.SUP in on) { p.baselineShift -= (em * 0.32f).roundToInt(); p.textSize *= 0.7f }
            if (Style.SUB in on) { p.baselineShift += (em * 0.12f).roundToInt(); p.textSize *= 0.7f }
        }
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        /** A little over regular: thin strokes break up on e-ink. */
        const val READ_WEIGHT = 470
    }
}
