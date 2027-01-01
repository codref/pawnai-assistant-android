package com.pawnai.reader.core

import kotlin.math.max

/** A line of a PDF's own contents; [page] from 0. */
data class PdfEntry(val title: String, val level: Int, val page: Int)

/** What the PDF engine of the platform gives. Not thread-safe. */
interface PdfSource : AutoCloseable {
    val pages: Int
    val title: String
    val author: String
    val outline: List<PdfEntry>
    fun page(i: Int): PdfPage
}

/** A PDF file, divided along its contents or, without any, every [STEP] pages. [name] stands in for a missing title. */
class PdfBook(val source: PdfSource, name: String, known: BookCard? = null) : BookFile {
    override val card: BookCard = known ?: divide(source, name)

    private val texts = object : LinkedHashMap<Int, PdfText>(4, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, PdfText>) = size > 3
    }

    /** The pages of a part, from 0. */
    fun range(part: Int): IntRange = card.parts[part].let { ((it.pageFrom ?: 1) - 1)..((it.pageTo ?: 1) - 1) }
    fun text(part: Int): PdfText = texts[part] ?: PdfText.of(range(part).map(source::page)).also { texts[part] = it }
    fun partOf(page: Int): Int = card.parts.indexOfLast { (it.pageFrom ?: 1) - 1 <= page }.coerceAtLeast(0)

    override fun markdown(part: Int): String = text(part).markdown
    override fun pageStarts(part: Int): List<Int> = text(part).starts
    override fun close() = source.close()

    override fun article(part: Int) = text(part).article
    override val pages: Int get() = source.pages
    override fun startPage(part: Int) = card.parts[part].pageFrom ?: 1
    override fun scale(part: Int): Scale {
        val t = text(part)
        val n = t.starts.size
        val first = range(part).first
        // A scan has no letters: there a place is a page.
        val scan = t.article.text.isBlank()
        return Scale(IntArray(n + 1) { if (scan) it else t.starts.getOrElse(it) { t.article.text.length } }, IntArray(n + 1) { first + it })
    }
    override fun seek(page: Int): Place {
        val n = (page - 1).coerceIn(0, pages - 1)
        val part = partOf(n)
        val t = text(part)
        val at = (n - range(part).first).coerceIn(0, t.starts.size - 1)
        return Place(part, if (t.article.text.isBlank()) at else t.starts[at])
    }

    companion object {
        /** Links and contents name a page of the file with it: `pdf:12`, from 0. */
        const val SCHEME = "pdf:"
        const val STEP = 20
        private const val LONGEST = 40
        /** What a page weighs in the reading progress: counting its letters would mean reading the whole file first. */
        private const val PAGE_CHARS = 2_000

        fun divide(s: PdfSource, name: String): BookCard {
            val n = s.pages
            if (n <= 0) throw UnreadableBook("This PDF has no pages.")
            val outline = s.outline.filter { it.page in 0 until n && it.title.isNotBlank() }.map { it.copy(title = it.title.replace(Regex("\\s+"), " ").trim().take(200)) }
            class Cut(val page: Int, val title: String, val level: Int)
            // A file that is one entry with everything below it divides at the next level.
            val level = outline.map { it.level }.distinct().sorted().firstOrNull { l -> outline.filter { it.level <= l }.distinctBy { it.page }.size >= 2 }
            val cuts = ArrayList<Cut>()
            if (level != null) for (e in outline) if (e.level <= level && e.page > (cuts.lastOrNull()?.page ?: -1)) cuts += Cut(e.page, e.title, e.level)
            if (cuts.isEmpty() || cuts[0].page > 0) cuts.add(0, Cut(0, if (cuts.isEmpty()) "" else "Opening pages", 1))
            val parts = ArrayList<Part>()
            cuts.forEachIndexed { i, c ->
                val end = (cuts.getOrNull(i + 1)?.page ?: n) - 1
                // A long chapter is laid out and sent in pieces, at its sections where it has any.
                val inner = if (end - c.page + 1 <= LONGEST) emptyList() else outline.filter { it.page in c.page + 1..end && it.level > c.level }
                var from = c.page
                var title = c.title
                while (from <= end) {
                    val limit = if (end - from + 1 <= LONGEST) end + 1 else {
                        val at = inner.filter { it.page - from in 8..LONGEST }
                        at.filter { it.level == at.minOf { x -> x.level } }.maxByOrNull { it.page }?.page ?: (from + STEP)
                    }
                    parts += Part(title.ifEmpty { "Pages ${from + 1}–$limit" }, max(1, c.level), (limit - from) * PAGE_CHARS, pageFrom = from + 1, pageTo = limit)
                    if (limit <= end) title = inner.firstOrNull { it.page == limit }?.title ?: if (c.title.isEmpty()) "" else "${c.title} (p. ${limit + 1})"
                    from = limit
                }
            }
            fun part(page: Int) = parts.indexOfLast { it.pageFrom!! - 1 <= page }.coerceAtLeast(0)
            val toc = outline.map { BookToc(part(it.page), it.level, it.title, SCHEME + it.page) }
            return BookCard(title(s.title, name), s.author.trim().take(200), Format.PDF, parts, toc, pages = n)
        }

        /** Many files carry the name of the program or draft they came from instead of a title. */
        private fun title(own: String, name: String): String {
            val t = own.replace(Regex("\\s+"), " ").trim()
            val poor = t.length < 4 || t.none { it.isLetter() } || Regex("(?i)^(untitled|microsoft word|title|slide 1|powerpoint).*|.*\\.(docx?|pptx?|indd|tex|dvi|qxd|pdf|rtf|odt|fm)$").matches(t)
            return (if (poor) name.substringAfterLast('/').removeSuffix(".pdf").removeSuffix(".PDF").replace('_', ' ').trim() else t).take(300)
        }
    }
}
