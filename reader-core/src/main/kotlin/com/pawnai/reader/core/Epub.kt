package com.pawnai.reader.core

import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** Where a link inside a book leads: the part, and the place in that part's text. */
data class Place(val part: Int, val offset: Int)

/**
 * An EPUB file. [known] is the card from an earlier opening: without it every document is read once, to divide the
 * book into parts.
 */
class Epub(file: File, known: BookCard? = null) : BookFile {
    private val zip = try { ZipFile(file) } catch (e: ZipException) { throw UnreadableBook("This file is damaged: it cannot be opened.") }
    private val names: Map<String, ZipEntry> by lazy { zip.entries().asSequence().filter { !it.isDirectory }.associateBy { it.name.lowercase() } }
    private var last: Pair<String, List<MdBlock>>? = null
    private lateinit var cover: String

    override val card: BookCard

    init {
        try {
            if (locked()) throw UnreadableBook("This book is protected (DRM). Only its shop's own app can open it.")
            card = known ?: read()
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
    }

    override fun close() = zip.close()

    // ── pages ──
    // BOOX counts the bytes of a book's documents, one after the other, and calls every 828 of them a page: found by
    // comparing its bookmarks with their files. The same here, so that a page has one number in both readers.

    private class Doc(val path: String, val start: Int, val size: Int)

    private val docs: List<Doc> by lazy {
        var at = 0L
        opf().spine.mapNotNull { p -> entry(p)?.let { e -> val size = e.size.coerceIn(0, 100L shl 20) + WRAP; Doc(p, at.coerceAtMost(MOST).toInt(), size.toInt()).also { at += size } } }
    }
    private val bytesInAll: Int by lazy { docs.lastOrNull()?.let { it.start + it.size } ?: 1 }
    private val articles = object : LinkedHashMap<Int, Article>(4, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Article>) = size > 4
    }
    private var scales: Pair<String, Map<Int, Scale>>? = null

    override fun article(part: Int): Article = articles[part] ?: Article.parse(markdown(part)).also { articles[part] = it }
    override val pages: Int get() = (bytesInAll + PAGE - 1) / PAGE

    override fun startPage(part: Int): Int {
        val p = card.parts[part]
        val doc = docs.firstOrNull { it.path == p.ref } ?: return 1
        // Exact at the start of a document, close by in the middle of one.
        val here = card.parts.withIndex().filter { it.value.ref == p.ref }
        val before = here.filter { it.index < part }.sumOf { it.value.chars.toLong() }
        return ((doc.start + doc.size * before / here.sumOf { it.value.chars.toLong() }.coerceAtLeast(1)) / PAGE).toInt() + 1
    }

    override fun scale(part: Int): Scale = scalesOf(card.parts[part].ref)[part] ?: Scale(intArrayOf(0), intArrayOf(0), PAGE)

    override fun seek(page: Int): Place {
        val want = (page.coerceIn(1, pages) - 1) * PAGE
        val doc = docs.lastOrNull { it.start <= want } ?: return Place(0, 0)
        val here = card.parts.indices.filter { card.parts[it].ref == doc.path }
        if (here.isEmpty()) {
            // A document without text: the next one that has any.
            val later = docs.dropWhile { it !== doc }.map { it.path }.toSet()
            return Place(card.parts.indexOfFirst { it.ref in later }.takeIf { it >= 0 } ?: (card.parts.size - 1), 0)
        }
        val all = scalesOf(doc.path)
        val part = here.firstOrNull { all.getValue(it).end > want } ?: here.last()
        return Place(part, all.getValue(part).offset(want))
    }

    /** Matches the letters of a document with those of its parts: tags take bytes too, and not evenly. */
    private fun scalesOf(path: String): Map<Int, Scale> {
        scales?.let { if (it.first == path) return it.second }
        val doc = docs.firstOrNull { it.path == path } ?: return emptyMap()
        val at = letters(entry(path)?.let { bytes(it, MAX_TEXT) } ?: ByteArray(0))
        val here = card.parts.indices.filter { card.parts[it].ref == path }
        val texts = here.map { article(it).text }
        val counts = texts.map { t -> t.count { !it.isWhitespace() } }
        val all = counts.sum().coerceAtLeast(1)
        fun byte(letter: Int): Int = doc.start + if (at.isEmpty()) (doc.size.toLong() * letter / all).toInt() else if (letter >= all) doc.size else at[(letter.toLong() * at.size / all).toInt().coerceIn(0, at.size - 1)]
        var before = 0
        val out = here.indices.associate { k ->
            val offsets = ArrayList<Int>(); val places = ArrayList<Int>()
            var n = 0
            texts[k].forEachIndexed { i, c -> if (i % STRIDE == 0) { offsets += i; places += byte(before + n) }; if (!c.isWhitespace()) n++ }
            // A document's head belongs to its first page.
            if (k == 0 && places.isNotEmpty()) places[0] = doc.start
            offsets += texts[k].length; places += byte(before + n)
            before += counts[k]
            here[k] to Scale(offsets.toIntArray(), places.toIntArray(), PAGE)
        }
        scales = path to out
        return out
    }

    /** The byte each letter of the body is at. */
    private fun letters(raw: ByteArray): IntArray {
        val out = IntArray(raw.size)
        var n = 0
        var i = find(raw, "<body", 0).coerceAtLeast(0)
        while (i < raw.size) {
            when (raw[i].toInt().toChar()) {
                '<' -> {
                    val name = if (i + 6 < raw.size) String(raw, i + 1, 6, Charsets.ISO_8859_1).lowercase() else ""
                    val close = if (name.startsWith("!--")) "-->" else if (name.startsWith("style")) "</style>" else if (name == "script") "</script>" else ">"
                    val e = find(raw, close, i)
                    i = if (e < 0) raw.size else e + close.length
                    continue
                }
                '&' -> {
                    out[n++] = i
                    val e = (i + 1..minOf(i + 10, raw.size - 1)).firstOrNull { raw[it] == ';'.code.toByte() }
                    if (e != null) i = e
                }
                ' ', '\n', '\r', '\t', '\u0000' -> Unit
                // The later bytes of a letter are not letters of their own.
                else -> if (raw[i].toInt() and 0xC0 != 0x80) out[n++] = i
            }
            i++
        }
        return out.copyOf(n)
    }

    private fun find(raw: ByteArray, what: String, from: Int): Int {
        for (i in from..raw.size - what.length) if (what.indices.all { raw[i + it].toInt().toChar().lowercaseChar() == what[it] }) return i
        return -1
    }

    override fun markdown(part: Int): String {
        val p = card.parts[part]
        return document(p.ref).subList(p.from, p.to.coerceAtMost(document(p.ref).size)).joinToString("\n\n") { it.md }
    }

    /** A picture of the text (`epub:…`), as it is in the file. */
    fun image(src: String): ByteArray? = entry(decode(src.removePrefix(SCHEME)))?.let { bytes(it, MAX_IMAGE) }

    fun coverImage(): ByteArray? {
        if (!::cover.isInitialized) opf()
        return cover.ifEmpty { null }?.let(::entry)?.let { bytes(it, MAX_IMAGE) }
    }

    /** The place an `epub:` link of the text leads to. */
    fun follow(href: String): Place? {
        val (path, id) = target(href)
        val parts = card.parts.withIndex().filter { it.value.ref == path }
        if (parts.isEmpty()) return null
        val blocks = document(path)
        val at = if (id.isEmpty()) -1 else blocks.indexOfFirst { id in it.ids }
        if (at < 0) return Place(parts.first().index, 0)
        val (i, p) = parts.firstOrNull { at < it.value.to } ?: parts.last()
        val before = Article.parse(blocks.subList(p.from, at.coerceAtLeast(p.from)).joinToString("\n\n") { it.md }).text.length
        return Place(i, if (before == 0) 0 else before + 1)
    }

    /** The text a note link leads to, to show beside the page; "" when it leads to a chapter. */
    fun note(href: String): String {
        val (path, id) = target(href)
        if (id.isEmpty() || card.parts.none { it.ref == path }) return ""
        val blocks = document(path)
        val at = blocks.indexOfFirst { id in it.ids }
        if (at < 0 || blocks[at].heading) return ""
        return Article.parse(blocks[at].md).text.take(1500)
    }

    // ── reading the file ──

    private fun locked(): Boolean {
        val e = entry("META-INF/encryption.xml") ?: return false
        return xml(e).select("*").filter { it.normalName().substringAfter(':') == "encrypteddata" }.any { d ->
            val how = d.allElements.firstOrNull { it.normalName().substringAfter(':') == "encryptionmethod" }?.attr("Algorithm").orEmpty()
            how !in FONT_ONLY
        }
    }

    private class Opf(val meta: Element, val items: Map<String, Pair<String, Element>>, val spine: List<String>, val toc: String, val nav: String)

    private fun opf(): Opf {
        val container = entry("META-INF/container.xml")?.let(::xml) ?: throw UnreadableBook("This is not an EPUB book.")
        val path = container.allElements.firstOrNull { local(it) == "rootfile" }?.attr("full-path")?.let(::clean) ?: throw UnreadableBook("This EPUB does not say where its text is.")
        val doc = entry(path)?.let(::xml) ?: throw UnreadableBook("This EPUB does not say where its text is.")
        val items = doc.allElements.filter { local(it) == "item" && it.id().isNotEmpty() }.associate { it.id() to (resolve(path, it.attr("href")) to it) }
        val spine = doc.allElements.firstOrNull { local(it) == "spine" }
        val refs = spine?.children().orEmpty().filter { local(it) == "itemref" }.mapNotNull { items[it.attr("idref")]?.first }
        val meta = doc.allElements.firstOrNull { local(it) == "metadata" } ?: doc
        fun prop(p: String) = items.values.firstOrNull { p in it.second.attr("properties").split(' ') }?.first.orEmpty()
        cover = prop("cover-image").ifEmpty {
            val id = meta.children().firstOrNull { local(it) == "meta" && it.attr("name") == "cover" }?.attr("content")
            items[id]?.takeIf { it.second.attr("media-type").startsWith("image/") }?.first.orEmpty()
        }
        return Opf(meta, items, refs.distinct(), items[spine?.attr("toc")]?.first.orEmpty().ifEmpty { items.values.firstOrNull { it.second.attr("media-type") == "application/x-dtbncx+xml" }?.first.orEmpty() }, prop("nav"))
    }

    private fun read(): BookCard {
        val opf = opf()
        fun dc(name: String) = opf.meta.children().filter { local(it) == name }.map { it.text().trim() }.filter { it.isNotEmpty() }
        // Every document, cut where it is too long to lay out at once.
        val parts = mutableListOf<Part>()
        val firstHeading = mutableListOf<String>()
        val where = mutableMapOf<String, Int>() // "path" and "path#id" → part
        for (path in opf.spine) {
            val blocks = document(path)
            if (blocks.isEmpty()) continue
            for ((from, to) in cut(blocks)) {
                val n = parts.size
                where.putIfAbsent(path, n)
                for (b in blocks.subList(from, to)) b.ids.forEach { where.putIfAbsent("$path#$it", n) }
                parts += Part("", chars = blocks.subList(from, to).sumOf { it.md.length + 2 }, ref = path, from = from, to = to)
                firstHeading += blocks.subList(from, to).firstOrNull { it.heading }?.let { Article.parse(it.md).text }.orEmpty()
            }
        }
        if (parts.isEmpty()) throw UnreadableBook("There is no text in this book.")
        val toc = (if (opf.nav.isNotEmpty()) navToc(opf.nav) else emptyList()).ifEmpty { if (opf.toc.isNotEmpty()) ncxToc(opf.toc) else emptyList() }.mapNotNull { (level, title, href) ->
            val (path, id) = split(href)
            val part = where["$path#$id"] ?: where[path] ?: return@mapNotNull null
            BookToc(part, level, title.take(200), if (id.isEmpty()) "" else "$path#$id")
        }
        val named = toc.groupBy { it.part }
        var chapter = ""
        val titled = parts.mapIndexed { i, p ->
            val t = named[i]?.first()
            val title = t?.title ?: firstHeading[i].take(200).ifEmpty { chapter }
            if (title.isNotEmpty()) chapter = title
            p.copy(title = title, level = t?.level ?: 1)
        }
        return BookCard(
            dc("title").firstOrNull().orEmpty(), dc("creator").distinct().joinToString(", "), Format.EPUB, titled, toc,
            dc("language").firstOrNull().orEmpty(), dc("date").firstOrNull().orEmpty().take(10), dc("publisher").firstOrNull().orEmpty(),
        )
    }

    /** Runs of blocks of at most [PART_CHARS], starting at a heading when there is one near. */
    private fun cut(blocks: List<MdBlock>): List<Pair<Int, Int>> {
        if (blocks.sumOf { it.md.length } <= PART_CHARS) return listOf(0 to blocks.size)
        val out = mutableListOf<Pair<Int, Int>>()
        var from = 0
        var size = 0
        blocks.forEachIndexed { i, b ->
            if (i > from && (size + b.md.length > PART_CHARS || (b.heading && size > PART_CHARS / 3))) { out += from to i; from = i; size = 0 }
            size += b.md.length
        }
        return out + (from to blocks.size)
    }

    private fun navToc(path: String): List<Triple<Int, String, String>> {
        val doc = entry(path)?.let(::xml) ?: return emptyList()
        val navs = doc.allElements.filter { local(it) == "nav" }
        val nav = navs.firstOrNull { "toc" in it.attr("epub:type").split(' ') } ?: navs.firstOrNull() ?: return emptyList()
        return nav.allElements.filter { it.normalName() == "a" && it.hasAttr("href") }.map { a ->
            Triple(a.parents().count { it.normalName() == "li" }.coerceAtLeast(1), a.text().trim(), resolve(path, a.attr("href")))
        }.filter { it.second.isNotEmpty() }
    }

    private fun ncxToc(path: String): List<Triple<Int, String, String>> {
        val doc = entry(path)?.let(::xml) ?: return emptyList()
        return doc.allElements.filter { local(it) == "navpoint" }.mapNotNull { p ->
            val title = p.children().firstOrNull { local(it) == "navlabel" }?.text()?.trim().orEmpty()
            val src = p.children().firstOrNull { local(it) == "content" }?.attr("src").orEmpty()
            if (title.isEmpty() || src.isEmpty()) null else Triple(p.parents().count { local(it) == "navpoint" } + 1, title, resolve(path, src))
        }
    }

    /** The blocks of one document. The last one is kept: its parts, links and pictures are asked for together. */
    private fun document(path: String): List<MdBlock> {
        last?.let { if (it.first == path) return it.second }
        val e = entry(path)
        val body = e?.let(::xml)?.let { d -> d.allElements.firstOrNull { it.normalName() == "body" } ?: d }
        val blocks = body?.let {
            HtmlToMarkdown(
                link = { href -> if (OUTSIDE.containsMatchIn(href)) href.takeIf { it.startsWith("http", true) }?.let(::address) else SCHEME + address(resolve(path, href).replace("%", "%25")) },
                image = { src -> if (OUTSIDE.containsMatchIn(src)) null else SCHEME + address(resolve(path, src).replace("%", "%25")) },
            ).convert(it)
        }.orEmpty().flatMap(::shorten)
        last = path to blocks
        return blocks
    }

    /** Pawn takes no part above a limit, and one endless paragraph would pass it. */
    private fun shorten(b: MdBlock): List<MdBlock> {
        if (b.md.length <= MAX_BLOCK || b.md.startsWith("`") || b.md.startsWith("|")) return listOf(b)
        val out = mutableListOf<MdBlock>()
        var at = 0
        while (at < b.md.length) {
            var end = minOf(b.md.length, at + MAX_BLOCK)
            if (end < b.md.length) end = b.md.lastIndexOf(". ", end).takeIf { it > at }?.plus(1) ?: end
            out += MdBlock(b.md.substring(at, end).trim(), b.heading && at == 0, if (at == 0) b.ids else emptySet())
            at = end
        }
        return out
    }

    private fun xml(e: ZipEntry): Document = Jsoup.parse(bytes(e, MAX_TEXT).inputStream(), null, "", Parser.xmlParser())

    private fun bytes(e: ZipEntry, max: Int): ByteArray = zip.getInputStream(e).use { s ->
        val out = java.io.ByteArrayOutputStream(e.size.coerceIn(0, 1L shl 20).toInt())
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw UnreadableBook("A piece of this book is too large to open.")
        }
        out.toByteArray()
    }

    private fun entry(path: String): ZipEntry? = zip.getEntry(path) ?: names[path.lowercase()]

    private fun local(e: Element) = e.normalName().substringAfter(':')

    companion object {
        /** Only the cover, without reading the book. */
        fun cover(file: File): ByteArray? = Epub(file, NOTHING).use { it.coverImage() }
        private val NOTHING = BookCard("", "", Format.EPUB, emptyList())

        const val SCHEME = "epub:"
        const val PART_CHARS = 60_000
        const val PAGE = 828
        /** What BOOX adds to every document. */
        private const val WRAP = 85
        private const val MOST = 1_500_000_000L
        private const val STRIDE = 256
        private const val MAX_BLOCK = 50_000
        private const val MAX_TEXT = 40 shl 20
        private const val MAX_IMAGE = 40 shl 20
        private val OUTSIDE = Regex("^[A-Za-z][A-Za-z0-9+.-]*:|^//")
        /** Fonts are often scrambled in books that are otherwise open. */
        private val FONT_ONLY = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")

        private fun split(href: String): Pair<String, String> = href.substringBefore('#') to href.substringAfter('#', "")

        private fun target(href: String): Pair<String, String> = split(href.removePrefix(SCHEME)).let { decode(it.first) to decode(it.second) }

        /** [href] as seen from the document [from], as a path in the file; the part after # stays. */
        internal fun resolve(from: String, href: String): String {
            val (path, id) = split(href)
            val decoded = decode(path)
            val full = if (decoded.isEmpty()) from else clean(if (decoded.startsWith("/")) decoded else from.substringBeforeLast('/', "") + "/" + decoded)
            return if (id.isEmpty()) full else "$full#${decode(id)}"
        }

        private fun decode(s: String) = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (e: IllegalArgumentException) { s }

        private fun clean(path: String): String {
            val out = ArrayDeque<String>()
            for (s in path.split('/')) when (s) { "", "." -> {}; ".." -> out.removeLastOrNull(); else -> out.addLast(s) }
            return out.joinToString("/")
        }

        /** Safe between the parentheses of a Markdown link. */
        private fun address(s: String): String = s.map { c -> if (c in " ()<>\\\"'" || c < ' ') "%%%02X".format(c.code) else c.toString() }.joinToString("")
    }
}
