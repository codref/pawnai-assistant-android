package com.pawnai.reader.core

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

enum class Style { BOLD, ITALIC, CODE, STRIKE, LINK, SUB, SUP }

data class Span(val start: Int, val end: Int, val style: Style, val href: String = "")

enum class Kind { TEXT, HEADING, CODE, ROW, IMAGE, RULE }

/**
 * One piece of an article, as shown. [text] is what the page draws; [root] gives, for each of its chars, the
 * position in [Article.text], where anchors are measured.
 */
class Block(
    val kind: Kind,
    val text: String,
    val root: IntArray,
    val spans: List<Span> = emptyList(),
    /** Heading level 1-6. */
    val level: Int = 0,
    /** List nesting and quote nesting. */
    val indent: Int = 0,
    val quote: Int = 0,
    /** "•" or "3." on the first paragraph of a list item. */
    val marker: String = "",
    /** Image address; [text] is empty and [alt] says what it shows. */
    val src: String = "",
    val alt: String = "",
) {
    /** The article range of display chars [start, end). */
    fun toRoot(start: Int, end: Int): IntRange? = if (end <= start || text.isEmpty()) null else root[start]..(root[end - 1])

    /** The display chars whose article position is in [start, end); empty when none is. */
    fun toDisplay(start: Int, end: Int): IntRange {
        val from = root.indexOfFirst { it >= start }
        val to = root.indexOfLast { it < end }
        return if (from < 0 || to < from) IntRange.EMPTY else from..to
    }
}

data class TocEntry(val block: Int, val level: Int, val title: String)

/** An article ready to be laid out, and the text its annotations are anchored on. */
class Article(val blocks: List<Block>, val text: String) {
    val toc: List<TocEntry> = blocks.mapIndexedNotNull { i, b -> if (b.kind == Kind.HEADING) TocEntry(i, b.level, b.text.replace('\n', ' ')) else null }

    /** The block that holds article position [offset] (or the nearest before it). */
    fun blockAt(offset: Int): Int =
        blocks.indexOfLast { it.root.isNotEmpty() && it.root[0] <= offset }.coerceAtLeast(0)

    companion object {
        fun parse(markdown: String): Article = Builder().build(markdown)
    }
}

/**
 * Markdown → blocks. The article text built on the way must equal the portal's: the rendered page's
 * textContent with blanks collapsed (contracts/reader/anchors.json).
 */
private class Builder {
    private val root = StringBuilder()
    private val blocks = mutableListOf<Block>()

    // The block being filled.
    private val out = StringBuilder()
    private var map = IntArray(256)
    private val spans = mutableListOf<Span>()
    private val images = mutableListOf<Block>()
    private var verbatim = false
    /** Inside an element the browser drops with its content, or hides. */
    private var dropped: String? = null
    private var hidden: String? = null

    fun build(markdown: String): Article {
        walkBlocks(PARSER.parse(markdown), Context())
        while (root.isNotEmpty() && root.last() == ' ') root.deleteCharAt(root.length - 1)
        return Article(blocks, root.toString())
    }

    private data class Context(val indent: Int = 0, val quote: Int = 0, val marker: String = "")

    private fun walkBlocks(parent: Node, ctx: Context) {
        var marker = ctx.marker
        for (n in children(parent)) {
            val c = ctx.copy(marker = marker)
            when (n) {
                is Paragraph -> flow(n, Kind.TEXT, c)
                is Heading -> flow(n, Kind.HEADING, c, n.level)
                is FencedCodeBlock -> code(n.literal, c)
                is IndentedCodeBlock -> code(n.literal, c)
                is BlockQuote -> walkBlocks(n, c.copy(quote = c.quote + 1))
                is ThematicBreak -> blocks += Block(Kind.RULE, "", IntArray(0))
                is HtmlBlock -> { html(n.literal); close(Kind.TEXT, c) }
                is TableBlock -> table(n, c)
                is ListItem -> error("list item outside a list")
                else -> if (n.firstChild is ListItem) list(n, c) else walkBlocks(n, c)
            }
            blank()
            marker = ""
        }
    }

    private fun list(n: Node, ctx: Context) {
        var number = (n as? OrderedList)?.markerStartNumber ?: 1
        for (item in children(n)) {
            walkBlocks(item, ctx.copy(indent = ctx.indent + 1, marker = if (n is OrderedList) "${number++}." else "•"))
            blank()
        }
    }

    private fun flow(n: Node, kind: Kind, ctx: Context, level: Int = 0) {
        inline(n)
        close(kind, ctx, level)
    }

    private fun code(literal: String, ctx: Context) {
        verbatim = true
        put(literal.trimEnd('\n'))
        verbatim = false
        close(Kind.CODE, ctx)
    }

    private fun table(n: Node, ctx: Context) {
        for (part in children(n)) for (row in children(part)) {
            if (row !is TableRow) continue
            children(row).filterIsInstance<TableCell>().forEachIndexed { i, cell ->
                if (i > 0) { blank(); show("  │  ", (root.length - 1).coerceAtLeast(0)) }
                val at = out.length
                inline(cell)
                if (part is TableHead && out.length > at) spans += Span(at, out.length, Style.BOLD)
            }
            close(Kind.ROW, ctx)
            blank()
        }
    }

    private fun inline(parent: Node) {
        val kids = children(parent).toList()
        var i = 0
        while (i < kids.size) {
            when (val n = kids[i]) {
                is Text -> {
                    // Brackets split a run into several nodes: wikilinks need it whole.
                    val run = StringBuilder(n.literal)
                    while (kids.getOrNull(i + 1) is Text) run.append((kids[++i] as Text).literal)
                    words(run.toString())
                }
                is Code -> styled(Style.CODE) { put(n.literal) }
                is Emphasis -> styled(Style.ITALIC) { inline(n) }
                is StrongEmphasis -> styled(Style.BOLD) { inline(n) }
                is Strikethrough -> styled(Style.STRIKE) { inline(n) }
                is Link -> styled(Style.LINK, n.destination) { inline(n) }
                is SoftLineBreak -> put(" ")
                is HardLineBreak -> { blank(); show("\n", (root.length - 1).coerceAtLeast(0)) }
                is HtmlInline -> tag(n.literal)
                is Image -> images += Block(Kind.IMAGE, "", IntArray(0), src = n.destination, alt = plain(n))
                else -> inline(n)
            }
            i++
        }
    }

    private fun words(run: String) {
        var at = 0
        for (m in WIKILINK.findAll(run)) {
            if (m.groupValues[1].isBlank()) continue
            put(run.substring(at, m.range.first))
            val parts = m.groupValues[1].split('|')
            styled(Style.LINK) { put((parts.getOrNull(1) ?: parts[0].substringBefore('#').substringAfterLast('/')).trim()) }
            at = m.range.last + 1
        }
        put(run.substring(at))
    }

    private inline fun styled(style: Style, href: String = "", fill: () -> Unit) {
        val at = out.length
        fill()
        if (out.length > at) spans += Span(at, out.length, style, href)
    }

    // ── HTML inside Markdown ──

    private val open = ArrayDeque<Triple<String, Int, Style>>()

    private fun html(literal: String) {
        var at = 0
        for (m in TAG.findAll(literal)) {
            put(unescape(literal.substring(at, m.range.first)))
            tag(m.value)
            at = m.range.last + 1
        }
        put(unescape(literal.substring(at)))
    }

    private fun tag(raw: String) {
        if (raw.startsWith("<!") || raw.startsWith("<?")) return
        val closing = raw.startsWith("</")
        val name = raw.drop(if (closing) 2 else 1).takeWhile { it.isLetterOrDigit() || it == '-' }.lowercase()
        if (closing) {
            if (name == dropped) dropped = null
            if (name == hidden) hidden = null
            val i = open.indexOfLast { it.first == name }
            if (i >= 0) {
                val (_, start, style) = open.removeAt(i)
                if (out.length > start) spans += Span(start, out.length, style)
            }
            return
        }
        when (name) {
            in DROPPED -> dropped = dropped ?: name
            "style" -> hidden = name
            "br" -> newline()
            "img" -> ATTR_SRC.find(raw)?.let { images += Block(Kind.IMAGE, "", IntArray(0), src = unescape(it.groupValues[1]), alt = "") }
            "p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6" -> newline()
        }
        STYLES[name]?.let { open += Triple(name, out.length, it) }
    }

    /** A break the browser draws without a character in the text. */
    private fun newline() {
        if (out.isNotEmpty() && out.last() != '\n') show("\n", root.length)
    }

    // ── filling the block ──

    private fun put(s: String) {
        if (dropped != null) return
        for (c in s) {
            if (isSpace(c)) {
                blank()
                if (hidden != null) continue
                if (verbatim) show(if (c == '\t') "    " else c.toString(), (root.length - 1).coerceAtLeast(0))
                else if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\n') show(" ", (root.length - 1).coerceAtLeast(0))
            } else {
                root.append(c)
                if (hidden == null) show(c.toString(), root.length - 1)
            }
        }
    }

    private fun blank() {
        if (root.isNotEmpty() && root.last() != ' ') root.append(' ')
    }

    private fun show(s: String, at: Int) {
        for (c in s) {
            if (out.length == map.size) map = map.copyOf(map.size * 2)
            map[out.length] = at
            out.append(c)
        }
    }

    private fun close(kind: Kind, ctx: Context, level: Int = 0) {
        var end = out.length
        while (end > 0 && isSpace(out[end - 1])) end--
        if (end > 0) {
            blocks += Block(
                kind, out.substring(0, end), map.copyOf(end),
                spans.mapNotNull { s -> s.copy(end = minOf(s.end, end)).takeIf { it.end > it.start } },
                level, ctx.indent, ctx.quote, ctx.marker,
            )
        }
        blocks += images.map { Block(Kind.IMAGE, "", IntArray(0), indent = ctx.indent, quote = ctx.quote, src = it.src, alt = it.alt) }
        out.clear(); spans.clear(); images.clear(); open.clear()
        dropped = null; hidden = null
    }

    private fun plain(n: Node): String = children(n).joinToString("") { (it as? Text)?.literal ?: plain(it) }

    private fun children(n: Node) = generateSequence(n.firstChild) { it.next }

    companion object {
        private val EXTENSIONS = listOf(
            TablesExtension.create(), AutolinkExtension.create(),
            StrikethroughExtension.builder().requireTwoTildes(true).build(),
        )
        private val PARSER: Parser = Parser.builder().extensions(EXTENSIONS).build()
        private val WIKILINK = Regex("""!?\[\[([^\[\n]+?)]]""")
        private val TAG = Regex("""<!--.*?-->|<[/!?]?[A-Za-z][^>]*>""", RegexOption.DOT_MATCHES_ALL)
        private val ATTR_SRC = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val DROPPED = setOf("script", "iframe", "noscript", "noembed", "noframes", "title", "template", "xmp", "svg", "math", "audio", "video")
        private val STYLES = mapOf(
            "b" to Style.BOLD, "strong" to Style.BOLD, "i" to Style.ITALIC, "em" to Style.ITALIC, "cite" to Style.ITALIC,
            "code" to Style.CODE, "kbd" to Style.CODE, "sub" to Style.SUB, "sup" to Style.SUP, "s" to Style.STRIKE, "del" to Style.STRIKE,
        )
        private val ENTITY = Regex("""&(#\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z]{2,8});""")
        private val NAMED = mapOf(
            "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0", "mdash" to "—", "ndash" to "–",
            "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "copy" to "©", "reg" to "®", "deg" to "°", "times" to "×", "euro" to "€",
        )

        fun unescape(s: String): String = ENTITY.replace(s) { m ->
            val name = m.groupValues[1]
            val code = when {
                name.startsWith("#x", true) -> name.drop(2).toIntOrNull(16)
                name.startsWith("#") -> name.drop(1).toIntOrNull()
                else -> return@replace NAMED[name] ?: m.value
            }
            if (code != null && Character.isValidCodePoint(code) && code != 0) String(Character.toChars(code)) else m.value
        }
    }
}
