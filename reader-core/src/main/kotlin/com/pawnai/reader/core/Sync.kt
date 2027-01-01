package com.pawnai.reader.core

import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.sdk.strings
import java.io.IOException
import java.util.zip.ZipException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** What to keep on the device without being asked. */
data class Policy(
    val autoDownload: Boolean = true,
    /** Stop downloading on our own past this much. */
    val capBytes: Long = 4L shl 30,
    val imageWidth: Int = 1200,
    val gray: Boolean = true,
)

data class Progress(val step: Step, val done: Int = 0, val total: Int = 0) {
    enum class Step { SENDING, LISTING, BOOKS, READING, AUDIO }
}

data class Report(
    val sent: Int = 0, val refused: Int = 0, val items: Int = 0, val removed: Int = 0, val marks: Int = 0, val downloaded: Int = 0,
    /** Articles that could not be downloaded this time; tried again next time. */
    val failed: Int = 0,
    val full: Boolean = false,
    /** The server lists nothing at all, so nothing was removed here. */
    val emptyServer: Boolean = false,
)

/** The server no longer knows this reader: pair again. The vault stays readable. */
class NotPaired : IOException("this reader is not paired")

/**
 * One sync, always in the same order: send what was written here, then take what changed there, then fill the
 * vault. Each step is safe to repeat, so a sync cut anywhere is finished by the next one.
 */
class Sync(
    private val store: Store, private val files: VaultFiles, private val api: ReaderApi, private val policy: Policy = Policy(),
    /** Opens the file of a book, to read out the text Pawn is missing. */
    private val openBook: (Book) -> BookFile? = { null },
) {

    fun run(cancelled: () -> Boolean = { false }, onProgress: (Progress) -> Unit = {}): Report = try {
        var r = send(Report(), onProgress)
        val could = store.books.possible
        r = pull(r, onProgress)
        // Pawn has just learned about books: what waited for that goes now.
        if (!could && store.books.possible) r = send(r, onProgress)
        if (!cancelled()) r = sendBooks(r, cancelled, onProgress)
        if (cancelled()) r else fill(r, cancelled, onProgress)
    } catch (e: HttpFailure) {
        throw if (e.code == 401) NotPaired() else e
    }

    /** Only the outbox: right after an edit, while online. */
    fun push(): Report = try {
        send(Report()) {}
    } catch (e: HttpFailure) {
        throw if (e.code == 401) NotPaired() else e
    }

    private fun send(start: Report, onProgress: (Progress) -> Unit): Report {
        var r = start
        while (true) {
            val batch = store.outbox(BATCH)
            if (batch.isEmpty()) return r
            onProgress(Progress(Progress.Step.SENDING, r.sent, r.sent + batch.size))
            val results = api.changes(batch.map { it.body })
            if (results.size != batch.size) throw IOException("the server answered ${results.size} of ${batch.size} changes")
            for ((p, res) in batch.zip(results)) {
                if (res.bool("ok") == true) {
                    store.settled(p, res.obj("annotation"))
                    r = r.copy(sent = r.sent + 1)
                } else if (p.op in setOf(Store.PUT, Store.DELETE, Store.CHAT, BookStore.PUT)) {
                    store.refuse(p.seq, res.str("error").orEmpty())
                    r = r.copy(refused = r.refused + 1)
                } else {
                    store.sent(p.seq) // a reading position of an article that is gone
                }
            }
        }
    }

    private fun pull(start: Report, onProgress: (Progress) -> Unit): Report {
        var r = start
        val manifest = api.manifest()
        val items = manifest.revs("items")
        val here = store.revs()
        if (items.isEmpty() && here.isNotEmpty()) return r.copy(emptyServer = true)

        val changed = items.filter { (id, rev) -> here[id] != rev }.keys.toList()
        for (part in changed.chunked(BATCH)) {
            onProgress(Progress(Progress.Step.LISTING, r.items, changed.size))
            api.items(part).forEach(store::putItem)
            r = r.copy(items = r.items + part.size)
        }
        val keep = store.itemsWithUnsent()
        for (id in here.keys - items.keys - keep) {
            store.deleteItem(id).forEach(files::delete)
            r = r.copy(removed = r.removed + 1)
        }

        // Before the marks: those of a book that is gone there stay here.
        store.books.pawnHas(if ("books" in manifest) manifest.revs("books").keys else null)
        val marks = manifest.revs("annotations")
        val marksHere = store.annotationRevs()
        for (part in marks.filter { (id, rev) -> marksHere[id] != rev }.keys.chunked(BATCH)) {
            api.annotations(part).filterNot { store.books.keptOut(it.str("item_id").orEmpty()) }.forEach(store::putAnnotation)
            r = r.copy(marks = r.marks + part.size)
        }
        (marksHere.keys - marks.keys - store.books.localMarks()).forEach(store::dropAnnotation)
        return r
    }

    /** The text of linked books, part by part. One cut off goes on where it stopped: Pawn says what it has. */
    private fun sendBooks(start: Report, cancelled: () -> Boolean, onProgress: (Progress) -> Unit): Report {
        var r = start
        if (!store.books.possible) return r
        for (book in store.books.unsent()) try {
            openBook(book)?.use { f ->
                val have = api.bookParts(book.id)
                val n = book.card.parts.size
                for (i in 0 until n) {
                    if (cancelled()) return r
                    onProgress(Progress(Progress.Step.BOOKS, i, n))
                    val text = f.markdown(i)
                    if (have[i] != Books.textHash(text)) api.putBookPart(book.id, i, text, f.pageStarts(i))
                }
                store.books.sent(book.id)
            }
        } catch (e: HttpFailure) {
            if (e.kind != HttpFailure.Kind.STATUS || e.code == 401) throw e
            r = r.copy(failed = r.failed + 1)
        } catch (e: UnreadableBook) {
            r = r.copy(failed = r.failed + 1)
        } catch (e: ZipException) {
            r = r.copy(failed = r.failed + 1)
        }
        return r
    }

    private fun fill(start: Report, cancelled: () -> Boolean, onProgress: (Progress) -> Unit): Report {
        var r = start
        val all = store.items(Shelf.ALL)
        val texts = all.filter { it.stale || (!it.onDevice && policy.autoDownload && !it.listOnly && it.status != "archived") }
        val audio = all.filter { it.hasAudio && it.savedAudio != it.audioRev && (it.audioHere || store.meta(wantAudio(it.id)) == "1") }
        var n = 0
        for ((step, list) in listOf(Progress.Step.READING to texts, Progress.Step.AUDIO to audio)) for (item in list) {
            if (cancelled()) return r
            if (store.item(item.id)?.let { it.removed || it.listOnly } != false) continue
            if (files.used() > policy.capBytes) return r.copy(full = true)
            onProgress(Progress(step, ++n, texts.size + audio.size))
            r = try {
                if (step == Progress.Step.READING) download(item.id) else downloadAudio(item.id)
                r.copy(downloaded = r.downloaded + 1)
            } catch (e: HttpFailure) {
                // One bad article does not stop the rest; a lost network or a refused token does.
                if (e.kind != HttpFailure.Kind.STATUS || e.code == 401) throw e
                r.copy(failed = r.failed + 1)
            }
        }
        return r
    }

    /** Brings one article and its pictures into the vault. A picture that is gone at its source is left out. */
    fun download(id: String) {
        val o = api.article(id)
        val item = o.obj("item") ?: throw HttpFailure(HttpFailure.Kind.STATUS, "no article", 502)
        store.putItem(item)
        val images = o.strings("images")
        val have = store.files(id)
        for (src in images) if (src !in have) try {
            api.image(id, src, policy.imageWidth, policy.gray).use { store.putFile(id, src, files.write(id, it.body)) }?.let(files::delete)
        } catch (e: HttpFailure) {
            if (e.kind != HttpFailure.Kind.STATUS || e.code == 401) throw e
        }
        store.putArticle(id, ArticleText(o.str("markdown").orEmpty(), o.str("notes").orEmpty(), o.str("narration").orEmpty()), item.str("text_rev").orEmpty())
        dropIfUnwanted(id)
    }

    fun downloadAudio(id: String, onBytes: (Long) -> Unit = {}) {
        val rev = store.item(id)?.audioRev ?: return
        val name = api.audio(id).use { files.write(id, it.body, onBytes) }
        store.putAudio(id, name, rev)?.let(files::delete)
        store.setMeta(wantAudio(id), "")
        dropIfUnwanted(id)
    }

    /** The user may take an article off the reader while it is on its way here. */
    private fun dropIfUnwanted(id: String) {
        if (store.item(id)?.let { it.removed || it.listOnly } == true) store.forgetArticle(id).forEach(files::delete)
    }

    private fun JsonObject.revs(key: String): Map<String, String> = obj(key).orEmpty().mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }

    companion object {
        private const val BATCH = 100
        /** Set when the user asks for a narration: it comes down by itself once Pawn has made it. */
        fun wantAudio(id: String) = "want_audio:$id"
    }
}
