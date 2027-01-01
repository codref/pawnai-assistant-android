package com.pawnai.reader.core

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** A paragraph, heading, list… as Markdown, and the names (`id`) that links can point at inside it. */
class MdBlock(val md: String, val heading: Boolean, val ids: Set<String>)

/**
 * XHTML of a book → Markdown that the reader and the portal turn back into the same text. Everything that Markdown
 * could take for markup is escaped, so nothing a book says can become a link, a list or a tag.
 */
class HtmlToMarkdown(
    /** An address in the document → the address to keep, or null to drop the link or picture. */
    private val link: (String) -> String?,
    private val image: (String) -> String?,
) {
    fun convert(body: Element): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        blocks(body, out)
        return out
    }

    /** Names on elements that left no text belong to what follows them. */
    private var carried = mutableSetOf<String>()

    private fun add(out: MutableList<MdBlock>, md: String, from: List<Node>, heading: Boolean = false) {
        from.forEach { ids(it, carried) }
        if (md.isBlank()) return
        out += MdBlock(md, heading, carried)
        carried = mutableSetOf()
    }

    private fun ids(n: Node, into: MutableSet<String>) {
        if (n !is Element) return
        for (e in n.allElements) {
            if (e.id().isNotEmpty()) into += e.id()
            if (e.normalName() == "a" && e.hasAttr("name")) into += e.attr("name")
        }
    }

    private fun blocks(parent: Element, out: MutableList<MdBlock>) {
        if (parent.id().isNotEmpty()) carried += parent.id()
        val run = mutableListOf<Node>()
        fun flush() {
            if (run.isNotEmpty()) add(out, paragraph(run), run.toList())
            run.clear()
        }
        for (n in parent.childNodes()) {
            val name = (n as? Element)?.normalName().orEmpty()
            if (n !is Element || (name !in SKIPPED && !isBlock(n))) { run += n; continue }
            flush()
            if (name in SKIPPED || n.hasAttr("hidden")) continue
            when (name) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    val text = inline(n.childNodes(), breaks = false).trim()
                    // A picture is not a title: it stands on its own.
                    if (text.startsWith("![") || text.isEmpty()) add(out, paragraph(n.childNodes()), listOf(n))
                    else add(out, "#".repeat(name[1] - '0') + " " + text, listOf(n), heading = true)
                }
                "ul", "ol" -> add(out, list(n), listOf(n))
                "blockquote" -> add(out, nested(n).lineSequence().joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }, listOf(n))
                "pre" -> add(out, code(n), listOf(n))
                "table" -> table(n)?.let { add(out, it, listOf(n)) } ?: n.select("td, th, caption").filter { it.closest("table") === n }.forEach { blocks(it, out) }
                "hr" -> add(out, "---", listOf(n))
                "dt" -> add(out, inline(n.childNodes()).trim().let { if (it.isEmpty()) "" else "<strong>$it</strong>" }, listOf(n))
                else -> if (n.children().any(::isBlock)) blocks(n, out) else add(out, paragraph(n.childNodes()), listOf(n))
            }
        }
        flush()
    }

    private fun isBlock(e: Element): Boolean = e.normalName() in BLOCKS || (e.normalName() !in setOf("svg", "math") && e.children().any(::isBlock))

    private fun nested(e: Element): String {
        val inner = mutableListOf<MdBlock>()
        val keep = carried
        blocks(e, inner)
        carried = keep // the caller collects the names itself
        return inner.joinToString("\n\n") { it.md }
    }

    private fun list(e: Element): String {
        var number = e.attr("start").toIntOrNull()?.coerceIn(0, 999_999) ?: 1
        val ordered = e.normalName() == "ol"
        val items = e.children().flatMap { if (it.normalName() == "li") listOf(it) else if (it.normalName() in setOf("ul", "ol")) it.children() else listOf(it) }
        return items.mapNotNull { li ->
            val text = nested(li)
            if (text.isBlank()) return@mapNotNull null
            val mark = if (ordered) "${number++}. " else "- "
            text.lineSequence().mapIndexed { i, l -> if (i == 0) mark + l else if (l.isEmpty()) l else " ".repeat(mark.length) + l }.joinToString("\n")
        }.joinToString("\n")
    }

    private fun code(e: Element): String {
        val text = e.wholeText().replace("\r\n", "\n").replace('\t', ' ').trim('\n').trimEnd()
        if (text.isBlank()) return ""
        val longest = Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0
        val fence = "`".repeat(maxOf(3, longest + 1))
        return "$fence\n$text\n$fence"
    }

    /** A table of short cells; null for one that only arranges the page. */
    private fun table(e: Element): String? {
        val rows = e.select("tr").filter { it.closest("table") === e }.map { r -> r.children().filter { it.normalName() in setOf("td", "th") } }.filter { it.isNotEmpty() }
        val width = rows.maxOfOrNull { it.size } ?: return ""
        if (width < 2 || rows.any { r -> r.any { c -> c.select("table, ul, ol, pre, blockquote").isNotEmpty() } }) return null
        val caption = e.children().firstOrNull { it.normalName() == "caption" }?.let { inline(it.childNodes(), breaks = false).trim() }.orEmpty()
        val lines = rows.map { r -> r.map { inline(it.childNodes(), breaks = false).trim() }.let { it + List(width - it.size) { "" } }.joinToString(" | ", "| ", " |") }
        return (if (caption.isEmpty()) "" else "$caption\n\n") + (listOf(lines[0], "|" + " --- |".repeat(width)) + lines.drop(1)).joinToString("\n")
    }

    private fun paragraph(nodes: List<Node>): String = inline(nodes).trim(' ', '\n').removeSuffix("\\").trimEnd()
        .lineSequence().joinToString("\n") { START.replace(it.trimStart(' ')) { m -> m.groupValues[1] + "\\" + m.groupValues[2] } }

    private fun inline(nodes: List<Node>, breaks: Boolean = true): String {
        val out = StringBuilder()
        nodes.forEach { inline(it, breaks, out) }
        return out.toString().replace(BLANKS, " ").replace(" \\\n", "\\\n").replace("\\\n ", "\\\n")
    }

    private fun inline(n: Node, breaks: Boolean, out: StringBuilder) {
        if (n is TextNode) { out.append(escape(n.wholeText)); return }
        if (n !is Element || n.normalName() in SKIPPED || n.hasAttr("hidden")) return
        fun kids() = inline(n.childNodes(), breaks)
        fun wrapped(open: String, close: String, s: String = kids()) {
            val core = s.trim(' ')
            if (core.isEmpty() || core.startsWith("\\\n")) { out.append(s); return }
            if (s.startsWith(" ")) out.append(' ')
            out.append(open).append(core).append(close)
            if (s.endsWith(" ")) out.append(' ')
        }
        when (n.normalName()) {
            // Tags, not asterisks: those depend on the letters around them.
            "em", "i", "cite", "dfn", "var" -> wrapped("<em>", "</em>")
            "strong", "b" -> wrapped("<strong>", "</strong>")
            "sup" -> wrapped("<sup>", "</sup>")
            "sub" -> wrapped("<sub>", "</sub>")
            "del", "s", "strike" -> wrapped("<del>", "</del>")
            "code", "kbd", "tt", "samp" -> wrapped("<code>", "</code>")
            "a" -> {
                val to = n.attr("href").takeIf { it.isNotEmpty() }?.let(link)
                val s = kids()
                if (to == null || s.isBlank() || s.contains("](")) out.append(s) else wrapped("[", "]($to)", s)
            }
            "br" -> out.append(if (breaks) "\\\n" else " ")
            "img", "image" -> {
                val src = listOf("src", "xlink:href", "href").firstNotNullOfOrNull { n.attr(it).ifEmpty { null } }?.let(image) ?: return
                out.append("![").append(escape(n.attr("alt")).replace('\n', ' ')).append("](").append(src).append(")")
            }
            // Drawn formulas and pictures: only an image inside can be shown.
            "svg" -> n.select("image").forEach { inline(it, breaks, out) }
            "math" -> out.append(escape(n.attr("alttext").ifEmpty { n.text() }))
            else -> out.append(kids())
        }
    }

    companion object {
        private val SKIPPED = setOf("script", "style", "head", "title", "template", "rt", "rp", "audio", "video", "iframe", "object", "noscript")
        private val BLOCKS = setOf(
            "p", "div", "section", "article", "aside", "header", "footer", "main", "nav", "figure", "figcaption", "blockquote", "pre", "table", "ul", "ol", "li",
            "dl", "dt", "dd", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "address", "center", "body", "tr", "td", "th", "tbody", "thead", "caption", "details", "summary",
        )
        private val BLANKS = Regex(" {2,}")
        private val SPACES = Regex("[ \\t\\r\\n\\u000C]+")
        /** What would start a list or an underline at the head of a line. */
        private val START = Regex("^(\\d{0,9})([-+=.)])(?=.)")
        private val SPECIAL = Regex("""[\\`*_\[\]<>#|~&!]""")

        /** One line of text that is nothing but text. */
        fun plain(text: String): String = START.replace(escape(text).trim(' ')) { m -> m.groupValues[1] + "\\" + m.groupValues[2] }

        fun escape(raw: String): String = raw.replace("\u00AD", "").replace(CONTROL, "").replace(SPACES, " ")
            // Two brackets are a link in the user's notes; an invisible joiner keeps these apart.
            .replace("[[", "[\u2060[")
            .replace(SPECIAL) { "\\" + it.value }
            .replace("://", "\\://")

        private val CONTROL = Regex("[\\u0000-\\u0008\\u000B\\u000E-\\u001F\\u007F]")
    }
}
