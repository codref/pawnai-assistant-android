package com.pawnai.reader.core

import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.str
import kotlin.math.abs
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** A book opened here at least once. */
data class Book(
    val id: String,
    val card: BookCard,
    val part: Int = 0,
    val offset: Int = 0,
    val share: Float = 0f,
    /** Of a PDF: "text" when it was last read as text, or "page:12" for the printed page, from 0. */
    val view: String = "",
    val readAt: String = "",
    /** Pawn has it: marks go up, and its text does until [sent]. */
    val linked: Boolean = false,
    /** The user keeps it, with its marks, on this device. */
    val keptOut: Boolean = false,
    val sent: Boolean = false,
    /** The file, or "" when it is no longer here. */
    val path: String = "",
    /** Where the device's own reader has it, when it was read there. */
    val elsewhere: Elsewhere? = null,
) {
    /** The place to open at instead of the one here: it was read there later, or only there. */
    val resume: Elsewhere? get() = elsewhere?.takeIf { e -> readAt.isEmpty() || (e.at.take(19) > readAt.take(19) && abs(e.share - share) > 0.01f) }
}

/** The device's own reader stopped at [page], from 1, of [pages], as it counts them. */
data class Elsewhere(val at: String, val page: Int, val pages: Int) { val share: Float get() = share(page, pages) }

/** How far a page is into the book, 0-1: nothing on the first one, all of it on the last. */
fun share(page: Int, pages: Int): Float = if (page >= pages) 1f else ((page - 1f) / pages).coerceIn(0f, 1f)

/** A file as a scan finds it. Nothing is opened for that. */
data class Found(val path: String, val size: Long, val modified: Long)

/** What the device's own library says about a file. */
data class Fact(val path: String, val title: String, val author: String, val cover: String, val readAt: String, val page: Int, val pages: Int) { val share: Float get() = if (pages > 0) share(page, pages) else 0f }

/** One line of the device shelf: a file, and what is known of the book in it. */
data class Volume(
    val path: String, val folder: String, val name: String, val format: Format, val size: Long,
    /** When it turned up here; "" for what the first scan found. */
    val seenAt: String,
    val title: String, val author: String, val cover: String,
    val readAt: String, val share: Float,
    /** The book's id once it was opened, else "". */
    val id: String, val linked: Boolean, val keptOut: Boolean, val marks: Int,
) {
    val key: String get() = id.ifEmpty { path }
    val here: Boolean get() = path.isNotEmpty()
}

enum class DeviceShelf { RECENT, MARKED, EPUB, PDF, ALL }

/** The device's own files, and the books among them that were opened. Marks are in [Store], next to those of articles. */
class BookStore internal constructor(private val store: Store, private val db: Db, private val clock: () -> String) {

    // ── files ──

    /** Takes in a complete scan. A file that moved keeps what is known of it. */
    fun scanned(found: List<Found>) = db.transaction {
        val known = db.query("SELECT path, size, mtime FROM shelf") { Found(it.text(0), it.long(1), it.long(2)) }.associateBy { it.path }
        val here = found.associateBy { it.path }
        val gone = (known.keys - here.keys).toMutableSet()
        for (f in found) {
            val old = known[f.path]
            if (old == f) continue
            val format = Format.of(f.path) ?: continue
            if (old != null) {
                // Another content under the same name: which book it is shows when it is opened.
                db.exec("UPDATE shelf SET size = ?, mtime = ?, book = '' WHERE path = ?", f.size, f.modified, f.path)
                continue
            }
            val name = f.path.substringAfterLast('/')
            val folder = f.path.substringBeforeLast('/')
            val from = gone.firstOrNull { it.substringAfterLast('/') == name && known[it]?.size == f.size } ?: gone.firstOrNull { known[it]?.size == f.size && known[it]?.modified == f.modified }
            if (from != null) {
                gone -= from
                db.exec("UPDATE shelf SET path = ?, name = ?, folder = ?, mtime = ? WHERE path = ?", f.path, name, folder, f.modified, from)
            } else {
                db.exec(
                    "INSERT INTO shelf (path, name, folder, format, size, mtime, seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    f.path, name, folder, format.name, f.size, f.modified, if (known.isEmpty()) "" else clock(),
                )
            }
        }
        gone.forEach { db.exec("DELETE FROM shelf WHERE path = ?", it) }
    }

    fun facts(list: List<Fact>) = db.transaction {
        for (f in list) db.exec(
            "UPDATE shelf SET title = ?, author = ?, cover = ?, device_read = ?, device_share = ?, device_page = ?, device_pages = ? WHERE path = ?",
            f.title, f.author, f.cover, f.readAt, (f.share * 1000).toInt(), f.page, f.pages, f.path,
        )
    }

    fun fileCount(): Int = db.query("SELECT COUNT(*) FROM shelf") { it.long(0).toInt() }.first()

    fun folders(): List<Pair<String, Int>> = db.query("SELECT folder, COUNT(*) FROM shelf GROUP BY folder ORDER BY folder COLLATE NOCASE") { it.text(0) to it.long(1).toInt() }

    fun volumes(shelf: DeviceShelf, folder: String = "", sort: Sort = Sort.NEWEST): List<Volume> {
        val all = everything().filter { v ->
            (folder.isEmpty() || v.folder == folder || v.folder.startsWith("$folder/")) && when (shelf) {
                DeviceShelf.RECENT -> v.readAt.isNotEmpty() || v.seenAt.isNotEmpty()
                DeviceShelf.MARKED -> v.marks > 0
                DeviceShelf.EPUB -> v.here && v.format == Format.EPUB
                DeviceShelf.PDF -> v.here && v.format == Format.PDF
                DeviceShelf.ALL -> v.here
            }
        }
        if (shelf == DeviceShelf.RECENT) return all.sortedByDescending { maxOf(it.readAt, it.seenAt) }
        return when (sort) {
            Sort.NEWEST -> all
            Sort.LAST_READ -> all.sortedByDescending { it.readAt }
            Sort.READ_FIRST -> all.sortedWith(compareByDescending<Volume> { it.share }.thenByDescending { it.readAt })
            Sort.UNREAD_FIRST -> all.sortedBy { it.share }
        }
    }

    fun volume(key: String): Volume? = everything().firstOrNull { it.key == key || it.path == key }

    /** Files by date, newest first, one line per book; then marked or read books whose file is gone. */
    private fun everything(): List<Volume> {
        val files = db.query("SELECT $FILE, $BOOK FROM shelf s LEFT JOIN books b ON b.id = s.book ORDER BY s.mtime DESC, s.path", row = ::volume)
        val here = files.map { it.id }.toSet()
        val lost = db.query("SELECT $NO_FILE, $BOOK FROM books b", row = ::volume).filter { it.id !in here && (it.marks > 0 || it.readAt.isNotEmpty()) }
        return files.distinctBy { it.key } + lost
    }

    private fun volume(r: Db.Row): Volume {
        val id = r.text(11)
        val own = r.text(14)
        val device = r.text(9)
        return Volume(
            r.text(0), r.text(1), r.text(2), Format.valueOf(r.text(3)), r.long(4), r.text(5),
            title = r.text(12).ifEmpty { r.text(6) }.ifEmpty { r.text(2).substringBeforeLast('.').replace('_', ' ') }, author = r.text(13).ifEmpty { r.text(7) }, cover = r.text(8),
            readAt = maxOf(own, device), share = (if (own.take(19) >= device.take(19)) r.long(15) else r.long(10)) / 1000f,
            id = id, linked = r.long(16) != 0L, keptOut = r.long(17) != 0L, marks = r.long(18).toInt(),
        )
    }

    /** By title, author, file name, and words of the marks. */
    fun search(words: String): List<Volume> {
        val terms = words.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        val inMarks = store.searchIds(words).filter(Books::isBook).toSet()
        return everything().filter { v -> v.id in inMarks && v.id.isNotEmpty() || "${v.title} ${v.author} ${v.name}".lowercase().let { t -> terms.all { it in t } } }
    }

    // ── books ──

    /** The book [id] was found in the file [path]. One Pawn already knows is linked again by itself. */
    fun opened(path: String, id: String, card: BookCard): Book = db.transaction {
        db.exec("UPDATE shelf SET book = ? WHERE path = ?", id, path)
        db.exec(
            "INSERT INTO books (id, format, title, author, card) VALUES (?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET card = excluded.card",
            id, card.format.name, card.title, card.author, card.toJson().toString(),
        )
        val b = get(id)!!
        if (!b.linked && !b.keptOut && id in inPawn()) link(id)
        store.index(id)
        get(id)!!
    }

    fun get(id: String): Book? = db.query(
        "SELECT id, card, part, at, share, view, read_at, linked, kept_out, sent, (SELECT path FROM shelf WHERE book = books.id ORDER BY path LIMIT 1) FROM books WHERE id = ?", id,
    ) {
        val there = db.query("SELECT device_read, device_page, device_pages FROM shelf WHERE book = ? AND device_pages > 0 ORDER BY device_read DESC LIMIT 1", id) { e -> Elsewhere(e.text(0), e.long(1).toInt(), e.long(2).toInt()) }.firstOrNull()
        Book(it.text(0), BookCard.of(PawnHttp.parse(it.text(1))), it.long(2).toInt(), it.long(3).toInt(), it.long(4) / 1000f, it.text(5), it.text(6), it.long(7) != 0L, it.long(8) != 0L, it.long(9) != 0L, it.text(10), there)
    }.firstOrNull()

    /** The book a file holds, when it was opened before and has not changed since. */
    fun idAt(f: Found): String = db.query("SELECT book FROM shelf WHERE path = ? AND size = ? AND mtime = ?", f.path, f.size, f.modified) { it.text(0) }.firstOrNull().orEmpty()

    fun title(id: String): String = db.query("SELECT title FROM books WHERE id = ?", id) { it.text(0) }.firstOrNull().orEmpty()

    fun setPlace(id: String, part: Int, offset: Int, total: Int, far: Float? = null) = db.transaction {
        val b = get(id) ?: return@transaction
        val share = ((far ?: b.card.share(part, offset, total)) * 1000).toInt()
        val now = clock()
        db.exec("UPDATE books SET part = ?, at = ?, share = ?, read_at = ? WHERE id = ?", part, offset, share, now, id)
        if (b.linked) store.queue(
            "item.read_pos", id,
            mapOf("item_id" to JsonPrimitive(id), "offset" to JsonPrimitive(share), "total" to JsonPrimitive(1000), "at" to JsonPrimitive(now)),
        )
    }

    fun setView(id: String, view: String) = db.exec("UPDATE books SET view = ? WHERE id = ?", view, id)

    // ── Pawn ──

    /** May something about this book go to Pawn? The first thing that does brings the book along. */
    internal fun admit(id: String): Boolean {
        val b = get(id) ?: return true // a mark made on another reader
        if (b.keptOut) return false
        if (!b.linked) link(id)
        return true
    }

    /** Sends the card first, then every mark Pawn does not have; the text follows with the next sync. */
    fun link(id: String) = db.transaction {
        val b = get(id) ?: return@transaction
        db.exec("UPDATE books SET linked = 1, kept_out = 0, sent = 0 WHERE id = ?", id)
        store.queue(PUT, id, mapOf("item_id" to JsonPrimitive(id), "card" to b.card.toJson()))
        store.annotations(id).filter { it.rev.isEmpty() }.forEach { store.queuePut(it, base = "") }
    }

    /** Pawn no longer has the book. Its marks stay here and go up again only if the user makes another. */
    internal fun unlinked(id: String) = db.transaction {
        db.exec("UPDATE books SET linked = 0, sent = 0 WHERE id = ?", id)
        store.forgetRevs(id)
        store.dropQueued(id)
    }

    fun keepOut(id: String, on: Boolean) = db.transaction {
        if (on) {
            store.dropQueued(id)
            db.exec("UPDATE books SET kept_out = 1, linked = 0 WHERE id = ?", id)
        } else {
            db.exec("UPDATE books SET kept_out = 0 WHERE id = ?", id)
            if (store.annotations(id).isNotEmpty() || id in inPawn()) link(id)
        }
    }

    /** Linked books whose text Pawn may not have in full. */
    fun unsent(): List<Book> = db.query("SELECT id FROM books WHERE linked = 1 AND sent = 0") { it.text(0) }.mapNotNull(::get).filter { it.path.isNotEmpty() }

    internal fun sent(id: String) = db.exec("UPDATE books SET sent = 1 WHERE id = ?", id)

    /** The books Pawn lists, or null when it is too old to know books. */
    internal fun pawnHas(ids: Set<String>?) = db.transaction {
        store.setMeta(CAN, if (ids == null) "0" else "1")
        if (ids == null) return@transaction
        store.setMeta(IN_PAWN, ids.joinToString(" "))
        val waiting = db.query("SELECT key FROM outbox WHERE op = '$PUT'") { it.text(0) }.toSet()
        val mine = db.query("SELECT id, linked FROM books WHERE kept_out = 0") { it.text(0) to (it.long(1) != 0L) }
        for ((id, linked) in mine) {
            if (linked && id !in ids && id !in waiting) unlinked(id)
            if (!linked && id in ids) link(id)
        }
    }

    /** Pawn understands books: until it says so, everything about them waits here. */
    val possible: Boolean get() = store.meta(CAN) == "1"

    /** Pawn answered, and is a version that does not know books. */
    val tooOld: Boolean get() = store.meta(CAN) == "0"

    private fun inPawn(): Set<String> = store.meta(IN_PAWN).split(' ').filter { it.isNotEmpty() }.toSet()

    /** Marks Pawn does not know on purpose: a sync must not take them for deleted ones. */
    internal fun localMarks(): Set<String> = db.query(
        "SELECT a.id FROM annotations a LEFT JOIN books b ON b.id = a.item_id WHERE a.item_id LIKE '${Books.PREFIX}%'" + if (possible) " AND b.linked = 0" else "",
    ) { it.text(0) }.toSet()

    internal fun keptOut(id: String): Boolean = db.query("SELECT kept_out FROM books WHERE id = ?", id) { it.long(0) != 0L }.firstOrNull() ?: false

    companion object {
        const val PUT = "book.put"
        private const val CAN = "pawn_can_books"
        private const val IN_PAWN = "pawn_books"
        private const val FILE = "s.path, s.folder, s.name, s.format, s.size, s.seen_at, s.title, s.author, s.cover, s.device_read, s.device_share"
        private const val NO_FILE = "'', '', '', b.format, 0, '', '', '', '', '', 0"
        private const val BOOK = "b.id, b.title, b.author, b.read_at, b.share, b.linked, b.kept_out, (SELECT COUNT(*) FROM annotations a WHERE a.item_id = b.id)"
        /**
         * The device's own page counts. And until now a book read there before opened here at its beginning, which
         * was then taken for the place: such a place is dropped, so that the one of the device counts again.
         */
        internal val PLACES = listOf(
            "ALTER TABLE shelf ADD COLUMN device_page INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE shelf ADD COLUMN device_pages INTEGER NOT NULL DEFAULT 0",
            "UPDATE books SET part = 0, at = 0, share = 0, read_at = '', view = CASE view WHEN 'text' THEN view ELSE '' END " +
                "WHERE share < 20 AND EXISTS (SELECT 1 FROM shelf s WHERE s.book = books.id AND s.device_share > books.share + 10)",
        )
        internal val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS books (id TEXT PRIMARY KEY, format TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL, card TEXT NOT NULL, part INTEGER NOT NULL DEFAULT 0, " +
                "at INTEGER NOT NULL DEFAULT 0, share INTEGER NOT NULL DEFAULT 0, view TEXT NOT NULL DEFAULT '', read_at TEXT NOT NULL DEFAULT '', " +
                "linked INTEGER NOT NULL DEFAULT 0, kept_out INTEGER NOT NULL DEFAULT 0, sent INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS shelf (path TEXT PRIMARY KEY, name TEXT NOT NULL, folder TEXT NOT NULL, format TEXT NOT NULL, size INTEGER NOT NULL, mtime INTEGER NOT NULL, " +
                "seen_at TEXT NOT NULL, title TEXT NOT NULL DEFAULT '', author TEXT NOT NULL DEFAULT '', cover TEXT NOT NULL DEFAULT '', device_read TEXT NOT NULL DEFAULT '', " +
                "device_share INTEGER NOT NULL DEFAULT 0, book TEXT NOT NULL DEFAULT '')",
            "CREATE INDEX IF NOT EXISTS shelf_book ON shelf (book)",
        )
    }
}

enum class Act { READ, MARKED, ANSWERED, SAVED, FOUND }

/** The last thing that happened to one document, wherever it is from. One of [item] and [volume] is set. */
data class Activity(val what: Act, val at: String, val count: Int = 0, val item: Item? = null, val volume: Volume? = null)

private const val NEW_FILES = 6

/** Everything that happened lately, one line per document, the newest first. */
fun Store.activity(limit: Int = 200): List<Activity> {
    val marks = markTimes()
    fun last(id: String, vararg more: Pair<Act, String>): Activity? {
        val m = marks[id]
        val all = more.toList() + listOfNotNull(m?.let { Act.MARKED to it.made }, m?.let { Act.ANSWERED to it.answered })
        // Times come from here and from the server, with and without fractions.
        val (what, at) = all.map { it.first to it.second.take(19) }.filter { it.second.isNotEmpty() }.maxByOrNull { it.second } ?: return null
        return Activity(what, at, when (what) { Act.MARKED -> m!!.count; Act.ANSWERED -> m!!.answers; else -> 0 })
    }
    val articles = items(Shelf.ALL).mapNotNull { i -> last(i.id, Act.SAVED to i.savedAt, Act.READ to i.lastRead)?.copy(item = i) }
    val files = books.volumes(DeviceShelf.ALL).plus(books.volumes(DeviceShelf.MARKED)).plus(books.volumes(DeviceShelf.RECENT)).distinctBy { it.key }
        .mapNotNull { v -> last(v.id, Act.FOUND to v.seenAt, Act.READ to v.readAt)?.copy(volume = v) }
    // Two hundred files copied at once are one event, not two hundred: the shelf has them all.
    var found = 0
    return (articles + files).sortedByDescending { it.at }.filter { it.what != Act.FOUND || ++found <= NEW_FILES }.take(limit)
}

/** [count] and [answers] are those of the last day there were any. */
data class MarkTimes(val made: String, val count: Int, val answered: String, val answers: Int)
