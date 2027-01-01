package com.pawnai.reader.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.Book
import com.pawnai.reader.core.BookCard
import com.pawnai.reader.core.BookFile
import com.pawnai.reader.core.Epub
import com.pawnai.reader.core.Format
import com.pawnai.reader.core.PdfBook
import com.pawnai.reader.core.Place
import com.pawnai.reader.core.Scale
import com.pawnai.reader.core.Stop
import com.pawnai.reader.core.UnreadableBook
import com.pawnai.reader.core.contents
import com.pawnai.reader.core.stops
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/** A book on the screen. Its file is read by one thread at a time; [close] waits for that. */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenBook(val book: Book, private val file: BookFile) {
    private val reader = Dispatchers.IO.limitedParallelism(1)
    private var closed = false
    val card: BookCard get() = file.card
    /** Pages as they are counted for the whole book, and its contents by them. */
    val pages: Int = file.pages
    val contents: List<Stop> = file.contents()
    val stops: List<Stop> = file.stops(contents)

    suspend fun scale(part: Int): Scale? = use { file.scale(part) }
    suspend fun seek(page: Int): Place? = use { file.seek(page) }
    /** A page out of [of], in our count. */
    fun pageOf(page: Int, of: Int): Int = file.pageOf(page, of)
    /** The page of a place in a part that may not be open: near enough for a ruler. */
    fun near(part: Int, offset: Int): Int {
        val p = card.parts.getOrNull(part) ?: return 1
        val from = file.startPage(part)
        val to = if (part + 1 < card.parts.size) file.startPage(part + 1) else pages
        return (from + (to - from) * (offset.toFloat() / p.chars.coerceAtLeast(1)).coerceIn(0f, 1f)).toInt().coerceIn(1, pages)
    }

    /** Null when the book was closed meanwhile. */
    private suspend fun <T> use(block: () -> T): T? = withContext(reader) { if (closed) null else block() }

    suspend fun article(part: Int): Article? = use { file.article(part) }
    /** Work on the file of a PDF. */
    suspend fun <T> pdf(block: (PdfBook, PdfiumSource) -> T): T? = use { (file as? PdfBook)?.let { block(it, it.source as PdfiumSource) } }
    /** A picture of the text, at most [width] wide. Asked for while the page is drawn: a chapter may hold too many to keep. */
    fun picture(src: String, width: Int): Bitmap? = synchronized(pictures) { pictures[src] } ?: raw(src)?.let { raw ->
        val by = Integer.highestOneBit((bounds(raw).first / width).coerceAtLeast(1))
        BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = by; inPreferredConfig = Bitmap.Config.RGB_565 })
    }?.also { synchronized(pictures) { pictures[src] = it } }
    /** The sizes of [all], those that can be shown. */
    suspend fun sizes(all: List<String>): Map<String, Pair<Int, Int>> = use {
        all.distinct().mapNotNull { src -> raw(src)?.let(::bounds)?.takeIf { it.first > 0 }?.let { src to it } }.toMap()
    }.orEmpty()

    private val pictures = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>) = size > 6
    }
    private fun raw(src: String): ByteArray? = runCatching { (file as? Epub)?.image(src) }.getOrNull()
    private fun bounds(raw: ByteArray): Pair<Int, Int> =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(raw, 0, raw.size, it) }.let { it.outWidth to it.outHeight }

    suspend fun follow(href: String): Place? = use {
        runCatching {
            if (file is PdfBook) file.seek(href.removePrefix(PdfBook.SCHEME).toInt() + 1) else (file as? Epub)?.follow(href)
        }.getOrNull()
    }

    suspend fun note(href: String): String = use { runCatching { (file as? Epub)?.note(href) }.getOrNull() }.orEmpty()
    suspend fun close() = withContext(reader) { closed = true; file.close() }

    companion object {
        fun file(c: Context, path: String, known: BookCard?): BookFile = when (Format.of(path)) {
            Format.EPUB -> Epub(File(path), known)
            Format.PDF -> PdfiumSource(c, File(path)).let { s -> try { PdfBook(s, path, known) } catch (e: Throwable) { s.close(); throw e } }
            else -> throw UnreadableBook("This kind of file cannot be read here.")
        }

        fun why(e: Exception): String = when (e) {
            is UnreadableBook -> e.message.orEmpty()
            is IOException -> "The file did not open. It may be damaged, or gone."
            else -> "This file did not open (${e.javaClass.simpleName})."
        }
    }
}
