package com.pawnai.reader.core

import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.str
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class Format { EPUB, PDF;
    companion object {
        fun of(name: String): Format? = when (name.substringAfterLast('.', "").lowercase()) { "epub" -> EPUB; "pdf" -> PDF; else -> null }
    }
}

/** A stretch of a book that is laid out, anchored and sent to Pawn on its own: a chapter, or a piece of a long one. */
data class Part(
    val title: String,
    val level: Int = 1,
    val chars: Int = 0,
    /** Where it is in the file: an EPUB's document and the blocks taken from it, or nothing for a PDF. */
    val ref: String = "",
    val from: Int = 0,
    val to: Int = 0,
    /** A PDF's pages, from 1 as people count them. */
    val pageFrom: Int? = null,
    val pageTo: Int? = null,
)

/** A line of the contents. [anchor] is the place inside the part, as the file names it. */
data class BookToc(val part: Int, val level: Int, val title: String, val anchor: String = "")

/** What a book is and how it is divided. Goes to Pawn as it is, and is kept so that a second opening is quick. */
data class BookCard(
    val title: String, val author: String, val format: Format, val parts: List<Part>, val toc: List<BookToc> = emptyList(),
    val lang: String = "", val published: String = "", val publisher: String = "", val pages: Int = 0,
) {
    fun toJson() = JsonObject(
        mapOf(
            "title" to JsonPrimitive(title), "author" to JsonPrimitive(author), "format" to JsonPrimitive(format.name.lowercase()),
            "lang" to JsonPrimitive(lang), "published" to JsonPrimitive(published), "publisher" to JsonPrimitive(publisher), "pages" to JsonPrimitive(pages),
            "parts" to JsonArray(parts.map { p ->
                JsonObject(buildMap {
                    put("title", JsonPrimitive(p.title)); put("level", JsonPrimitive(p.level)); put("chars", JsonPrimitive(p.chars))
                    if (p.ref.isNotEmpty()) { put("ref", JsonPrimitive(p.ref)); put("from", JsonPrimitive(p.from)); put("to", JsonPrimitive(p.to)) }
                    p.pageFrom?.let { put("page_from", JsonPrimitive(it)) }
                    p.pageTo?.let { put("page_to", JsonPrimitive(it)) }
                })
            }),
            "toc" to JsonArray(toc.map { JsonObject(mapOf("part" to JsonPrimitive(it.part), "level" to JsonPrimitive(it.level), "title" to JsonPrimitive(it.title), "anchor" to JsonPrimitive(it.anchor))) }),
        ),
    )

    /** How far [offset] of [total] in [part] is into the whole book, 0-1. */
    fun share(part: Int, offset: Int, total: Int): Float {
        val all = parts.sumOf { it.chars.coerceAtLeast(1) }.coerceAtLeast(1)
        val before = parts.take(part).sumOf { it.chars.coerceAtLeast(1) }
        val here = (parts.getOrNull(part)?.chars ?: 0).coerceAtLeast(1) * (if (total <= 0) 0f else offset.toFloat() / total)
        return ((before + here) / all).coerceIn(0f, 1f)
    }

    companion object {
        fun of(o: JsonObject): BookCard {
            fun s(k: String) = o.str(k).orEmpty()
            return BookCard(
                s("title"), s("author"), if (s("format") == "pdf") Format.PDF else Format.EPUB,
                o.list("parts").map { Part(it.str("title").orEmpty(), it.int("level") ?: 1, it.int("chars") ?: 0, it.str("ref").orEmpty(), it.int("from") ?: 0, it.int("to") ?: 0, it.int("page_from"), it.int("page_to")) },
                o.list("toc").map { BookToc(it.int("part") ?: 0, it.int("level") ?: 1, it.str("title").orEmpty(), it.str("anchor").orEmpty()) },
                s("lang"), s("published"), s("publisher"), o.int("pages") ?: 0,
            )
        }
    }
}

/** An open book file. Its text comes part by part, always the same for the same file: anchors rely on that. */
interface BookFile : AutoCloseable {
    val card: BookCard
    fun markdown(part: Int): String
    /** A PDF part: where each of its pages starts in the part's text. */
    fun pageStarts(part: Int): List<Int> = emptyList()
    fun article(part: Int): Article = Article.parse(markdown(part))

    /** How many pages the book has as people count them: they stay the same in every text size. */
    val pages: Int
    /** The page a part starts on, from 1. Quick, for lists. */
    fun startPage(part: Int): Int
    /** The pages inside a part. */
    fun scale(part: Int): Scale
    /** Where page [page] starts. */
    fun seek(page: Int): Place

    /** The same for a page out of [of], where someone else counts them differently. */
    fun seek(page: Int, of: Int): Place = seek(pageOf(page, of))
    fun pageOf(page: Int, of: Int): Int = if (of == pages || of <= 0) page.coerceIn(1, pages) else 1 + ((page - 1).toLong() * pages / of).toInt().coerceIn(0, pages - 1)
}

/** Places in a part's text and where they are in the book, in units of which [unit] make a page. Both lists rise. */
class Scale(private val offsets: IntArray, private val at: IntArray, private val unit: Int = 1) {
    /** The page, from 1, that holds [offset]. */
    fun page(offset: Int): Int = position(offset) / unit + 1

    fun position(offset: Int): Int {
        val i = offsets.indexOfLast { it <= offset }.coerceAtLeast(0)
        if (i == offsets.size - 1) return at[i]
        val far = offsets[i + 1] - offsets[i]
        return at[i] + if (far <= 0) 0 else ((offset - offsets[i]).coerceIn(0, far - 1).toLong() * (at[i + 1] - at[i]) / far).toInt()
    }

    /** The first place that is not before [position]. */
    fun offset(position: Int): Int {
        var low = offsets.first()
        var high = offsets.last()
        while (low < high) { val mid = (low + high) / 2; if (position(mid) >= position) high = mid else low = mid + 1 }
        return low
    }

    val end: Int get() = at.last()
}

/** A chapter to go to by a tap: a line of the contents, and the page it is on. */
data class Stop(val page: Int, val toc: BookToc)

/** The contents with their pages. A section inside a part of an EPUB has the page of that part. */
fun BookFile.contents(): List<Stop> = card.toc.ifEmpty { card.parts.mapIndexed { i, p -> BookToc(i, p.level, p.title.ifBlank { "Part ${i + 1}" }) } }
    .map { t -> Stop(t.anchor.removePrefix(PdfBook.SCHEME).takeIf { it != t.anchor }?.toIntOrNull()?.plus(1) ?: startPage(t.part), t) }

/** The chapters worth a mark on a ruler, in the order of the book, one for each place. */
fun BookFile.stops(all: List<Stop> = contents()): List<Stop> {
    // Sections of sections are for the contents: here they would only crowd.
    val top = all.filter { it.toc.level <= 2 }.takeIf { it.size > 1 } ?: all
    return top.sortedWith(compareBy({ it.toc.part }, { it.page })).distinctBy { if (card.format == Format.PDF) it.page else it.toc.part }
}

/** Protected files cannot be read here; [message] is for the user. */
class UnreadableBook(message: String) : IOException(message)

object Books {
    const val PREFIX = "book:"

    fun isBook(id: String) = id.startsWith(PREFIX)

    /** The same file is the same book, wherever it is and whatever its name. */
    fun idOf(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s ->
            val buf = ByteArray(1 shl 18)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return PREFIX + hex(md.digest()).take(32)
    }

    /** As the server computes it (pawnai: books.text_hash), so that it can say which parts it has. */
    fun textHash(markdown: String): String = hex(MessageDigest.getInstance("SHA-256").digest(markdown.toByteArray())).take(32)

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
