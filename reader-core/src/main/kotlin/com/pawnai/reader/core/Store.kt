package com.pawnai.reader.core

import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The few things the store needs from SQLite; the app runs it on SQLCipher, the tests on plain SQLite. */
interface Db : AutoCloseable {
    fun exec(sql: String, vararg args: Any?)
    fun <T> query(sql: String, vararg args: Any?, row: (Row) -> T): List<T>
    fun <T> transaction(block: () -> T): T

    interface Row {
        fun text(i: Int): String
        fun long(i: Int): Long
    }
}

/** An edit waiting for the server. [seq] changes when a newer edit replaces it. */
data class Pending(val seq: Long, val op: String, val key: String, val body: JsonObject, val error: String = "")

/** [REMOVED]: what the user took off this reader. No other shelf shows those. */
enum class Shelf { UNREAD, DEVICE, ANNOTATED, READ, ALL, REMOVED }

enum class Sort {
    /** Saved last, first. */
    NEWEST,
    LAST_READ,
    /** Finished ones, then those begun, the furthest read first. */
    READ_FIRST,
    /** Not begun, then those begun, then finished ones. */
    UNREAD_FIRST,
}

/**
 * Everything the reader keeps, in one encrypted database: the list, the articles, the marks, and the edits the
 * server has not seen. An edit is stored together with its outbox entry, so a crash loses neither.
 */
class Store(private val db: Db, private val clock: () -> String) {

    init {
        val version = db.query("PRAGMA user_version") { it.long(0) }.first()
        if (version < 1) db.transaction {
            SCHEMA.forEach { db.exec(it) }
            db.exec("PRAGMA user_version = 1")
        }
        if (version < 2) db.transaction {
            db.exec("ALTER TABLE items ADD COLUMN removed INTEGER NOT NULL DEFAULT 0")
            db.exec("PRAGMA user_version = 2")
        }
        if (version < 3) db.transaction {
            db.exec("ALTER TABLE items ADD COLUMN list_only INTEGER NOT NULL DEFAULT 0")
            db.exec("PRAGMA user_version = 3")
        }
        if (version < 4) db.transaction {
            BookStore.SCHEMA.forEach { db.exec(it) }
            db.exec("PRAGMA user_version = 4")
        }
        if (version < 5) db.transaction {
            BookStore.PLACES.forEach { db.exec(it) }
            db.exec("PRAGMA user_version = 5")
        }
    }

    /** The device's own files. */
    val books = BookStore(this, db, clock)

    // ── items ──

    fun items(shelf: Shelf, collection: String = "", sort: Sort = Sort.NEWEST): List<Item> {
        val where = when (shelf) {
            Shelf.UNREAD -> "i.status NOT IN ('read', 'archived')"
            Shelf.DEVICE -> "i.saved_text <> ''"
            Shelf.ANNOTATED -> "EXISTS (SELECT 1 FROM annotations a WHERE a.item_id = i.id)"
            Shelf.READ -> "i.status = 'read'"
            Shelf.ALL, Shelf.REMOVED -> "1 = 1"
        } + " AND i.removed = " + if (shelf == Shelf.REMOVED) 1 else 0
        val newest = if (collection.isEmpty()) select("WHERE $where ORDER BY i.saved_at DESC, i.id")
        else select("WHERE $where AND i.collection = ? ORDER BY i.saved_at DESC, i.id", collection)
        // Sorting keeps the order of equals: the newest first among them.
        return when (sort) {
            Sort.NEWEST -> newest
            Sort.LAST_READ -> newest.sortedByDescending { it.lastRead }
            Sort.READ_FIRST -> newest.sortedWith(compareByDescending<Item> { it.readShare }.thenByDescending { it.lastRead })
            Sort.UNREAD_FIRST -> newest.sortedBy { it.readShare }
        }
    }

    fun item(id: String): Item? = select("WHERE i.id = ?", id).firstOrNull()

    /** Those of [ids] that are on a shelf here, in that order. */
    fun byIds(ids: List<String>): List<Item> = ids.mapNotNull(::item).filter { !it.removed }

    fun collections(): List<Pair<String, Int>> =
        db.query("SELECT collection, COUNT(*) FROM items WHERE collection <> '' AND removed = 0 GROUP BY collection ORDER BY collection") { it.text(0) to it.long(1).toInt() }

    fun revs(): Map<String, String> = db.query("SELECT id, rev FROM items") { it.text(0) to it.text(1) }.toMap()

    /** Local edits still waiting win over what the server says about the same thing. */
    fun putItem(o: JsonObject) = db.transaction {
        val id = o.str("id") ?: return@transaction
        val waiting = pending(id)
        var merged = o
        waiting.firstOrNull { it.op == "item.status" }?.let { merged = merged.with("status", JsonPrimitive(it.body.str("status"))) }
        waiting.firstOrNull { it.op == "item.read_pos" }?.let { merged = merged.with("read_pos", it.body) }
        write(id, merged)
        index(id)
    }

    fun deleteItem(id: String): List<String> = db.transaction {
        val gone = files(id).values.toList()
        for (t in listOf("articles", "files", "annotations")) db.exec("DELETE FROM $t WHERE item_id = ?", id)
        db.exec("DELETE FROM items WHERE id = ?", id)
        db.exec("DELETE FROM search WHERE id = ?", id)
        setReduced(id, false)
        gone
    }

    fun setStatus(id: String, status: String) = db.transaction {
        val o = json(id) ?: return@transaction
        // As the server does it, so that the order by reading is right before the next sync.
        val at = if (status == "unread") "" else o.str("read_at").orEmpty().ifEmpty { if (status == "read") clock() else "" }
        write(id, o.with("status", JsonPrimitive(status)).with("read_at", JsonPrimitive(at)))
        queue("item.status", id, mapOf("item_id" to JsonPrimitive(id), "status" to JsonPrimitive(status)))
    }

    fun setReadPos(id: String, offset: Int, total: Int) = db.transaction {
        val o = json(id) ?: return@transaction
        val pos = mapOf("item_id" to JsonPrimitive(id), "offset" to JsonPrimitive(offset), "total" to JsonPrimitive(total), "at" to JsonPrimitive(clock()))
        write(id, o.with("read_pos", JsonObject(pos)))
        queue("item.read_pos", id, pos)
    }

    fun setPlayPos(id: String, seconds: Double, state: String) = db.transaction {
        val o = json(id) ?: return@transaction
        write(id, o.with("play_position_s", JsonPrimitive(if (state == "ended") 0.0 else seconds)))
        queue("item.play", id, mapOf("item_id" to JsonPrimitive(id), "position_s" to JsonPrimitive(seconds), "state" to JsonPrimitive(state)))
    }

    private fun json(id: String): JsonObject? = db.query("SELECT json FROM items WHERE id = ?", id) { PawnHttp.parse(it.text(0)) }.firstOrNull()

    private fun write(id: String, o: JsonObject) {
        fun s(k: String) = o.str(k).orEmpty()
        db.exec(
            "INSERT INTO items (id, rev, json, status, collection, saved_at) VALUES (?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT(id) DO UPDATE SET rev = excluded.rev, json = excluded.json, status = excluded.status, " +
                "collection = excluded.collection, saved_at = excluded.saved_at",
            id, s("rev"), o.toString(), s("status"), s("collection"), s("saved_at"),
        )
    }

    private fun select(tail: String, vararg args: Any?): List<Item> = db.query(
        "SELECT i.json, i.saved_text, i.saved_audio, (SELECT COUNT(*) FROM annotations a WHERE a.item_id = i.id), i.removed, i.list_only FROM items i $tail", *args,
    ) { Item.of(PawnHttp.parse(it.text(0)), it.text(1), it.text(2), it.long(3).toInt(), it.long(4) != 0L, it.long(5) != 0L) }

    // ── articles and files ──

    fun article(id: String): ArticleText? =
        db.query("SELECT markdown, notes, narration FROM articles WHERE item_id = ?", id) { ArticleText(it.text(0), it.text(1), it.text(2)) }.firstOrNull()

    /** The text is complete on this device once its pictures are too: [textRev] marks that. */
    fun putArticle(id: String, a: ArticleText, textRev: String) = db.transaction {
        db.exec("INSERT OR REPLACE INTO articles (item_id, markdown, notes, narration) VALUES (?, ?, ?, ?)", id, a.markdown, a.notes, a.narration)
        db.exec("UPDATE items SET saved_text = ? WHERE id = ?", textRev, id)
        index(id)
    }

    /** Takes an article off the device; its marks stay. Returns the files to delete. */
    fun forgetArticle(id: String): List<String> = db.transaction {
        val gone = files(id).values.toList()
        db.exec("DELETE FROM articles WHERE item_id = ?", id)
        db.exec("DELETE FROM files WHERE item_id = ?", id)
        db.exec("UPDATE items SET saved_text = '', saved_audio = '' WHERE id = ?", id)
        index(id)
        gone
    }

    /**
     * Takes an article off this reader for good: no shelf, search or list of marks shows it and no sync fetches it.
     * Its row stays, or the next sync would take it for a new one, and so do its marks, which are Pawn's too: those
     * not sent yet still go up. Returns the files to delete.
     */
    fun remove(id: String): List<String> = db.transaction {
        db.exec("UPDATE items SET removed = 1 WHERE id = ?", id)
        setMeta(Sync.wantAudio(id), "")
        setReduced(id, false)
        forgetArticle(id)
    }

    /** Back on its shelves; its text comes with the next sync, or when it is opened. */
    fun restore(id: String) = db.exec("UPDATE items SET removed = 0, list_only = 0 WHERE id = ?", id)

    /** Keeps an article on the list only: its text leaves, and a sync does not fetch it. Returns the files to delete. */
    fun unload(id: String): List<String> = db.transaction {
        db.exec("UPDATE items SET list_only = 1 WHERE id = ?", id)
        setMeta(Sync.wantAudio(id), "")
        forgetArticle(id)
    }

    /** The user wants its text here again: this download, or the next sync's, may keep it. */
    fun wanted(id: String) = db.exec("UPDATE items SET list_only = 0 WHERE id = ?", id)

    fun removedCount(): Int = db.query("SELECT COUNT(*) FROM items WHERE removed = 1") { it.long(0).toInt() }.first()

    /** Address → file name of the pictures, and "audio" → the narration. */
    fun files(id: String): Map<String, String> = db.query("SELECT src, name FROM files WHERE item_id = ?", id) { it.text(0) to it.text(1) }.toMap()

    fun allFiles(): Set<String> = db.query("SELECT name FROM files") { it.text(0) }.toSet()

    /** Returns the file this one replaces, to delete. */
    fun putFile(id: String, src: String, name: String): String? = db.transaction {
        val old = files(id)[src]
        db.exec("INSERT OR REPLACE INTO files (item_id, src, name) VALUES (?, ?, ?)", id, src, name)
        old
    }

    fun putAudio(id: String, name: String, audioRev: String): String? = db.transaction {
        val old = putFile(id, AUDIO, name)
        db.exec("UPDATE items SET saved_audio = ? WHERE id = ?", audioRev, id)
        old
    }

    // ── marks ──

    fun annotations(itemId: String): List<Annotation> = marks("WHERE a.item_id = ? ORDER BY a.created_at, a.id", itemId)
    fun annotation(id: String): Annotation? = marks("WHERE a.id = ?", id).firstOrNull()
    fun recentAnnotations(limit: Int = 300): List<Annotation> =
        marks("WHERE a.item_id NOT IN (SELECT id FROM items WHERE removed = 1) ORDER BY a.created_at DESC, a.id LIMIT ?", limit)
    /** Per document: when it was last marked and last answered. */
    fun markTimes(): Map<String, MarkTimes> = db.query("SELECT item_id, created_at, json FROM annotations") { Triple(it.text(0), it.text(1), PawnHttp.parse(it.text(2))) }
        .groupBy { it.first }.mapValues { (_, list) ->
            val made = list.maxOf { it.second }
            val answers = list.filter { !it.third.str("answer_md").isNullOrBlank() }.map { it.third.str("updated_at") ?: it.second }
            val answered = answers.maxOrNull().orEmpty()
            MarkTimes(made, list.count { it.second.take(10) == made.take(10) }, answered, answers.count { it.take(10) == answered.take(10) })
        }
    fun annotationRevs(): Map<String, String> = db.query("SELECT id, rev FROM annotations") { it.text(0) to it.text(1) }.toMap()

    private fun marks(tail: String, vararg args: Any?): List<Annotation> = db.query(
        "SELECT a.json, EXISTS (SELECT 1 FROM outbox o WHERE o.key = a.id) FROM annotations a $tail", *args,
    ) { Annotation.of(PawnHttp.parse(it.text(0)), it.long(1) != 0L) }

    /** Saves the user's edit and queues it. */
    fun edit(a: Annotation) = db.transaction {
        val old = annotation(a.id)
        val was = pending(a.id).firstOrNull { it.op == PUT }
        val json = annotationJson(a.copy(createdAt = a.createdAt.ifEmpty { clock() }, rev = old?.rev.orEmpty()))
        val out = Books.isBook(a.itemId) && !books.admit(a.itemId)
        store(a.id, a.itemId, if (out) "" else old?.rev.orEmpty(), a.createdAt.ifEmpty { clock() }, json)
        // The text the server last had: what a later merge compares with, however many edits pile up here.
        val base = was?.body?.str("base_body") ?: if (old?.rev.isNullOrEmpty()) "" else old.body
        if (!out) queuePut(a, base)
        index(a.itemId)
    }

    internal fun queuePut(a: Annotation, base: String) {
        queue(
            PUT, a.id,
            mapOf(
                "id" to JsonPrimitive(a.id), "item_id" to JsonPrimitive(a.itemId), "anchor" to (a.anchor?.toJson() ?: JsonNull),
                "body_md" to JsonPrimitive(a.body), "base_body" to JsonPrimitive(base), "color" to JsonPrimitive(a.color),
                "strokes" to (a.ink?.toJson() ?: JsonNull),
            ),
        )
        // A chat asked for about this mark comes after it.
        pending(a.id).firstOrNull { it.op == CHAT }?.let { queue(CHAT, a.id, it.body) }
    }

    /**
     * Opens a chat about an article, a book, or a mark in it, in the portal: now, or with the next sync. False when
     * the user keeps the book out of Pawn.
     */
    fun discuss(itemId: String, annotationId: String = "", part: Int? = null): Boolean = db.transaction {
        if (Books.isBook(itemId) && !books.admit(itemId)) return@transaction false
        val body = buildMap<String, JsonElement> {
            put("item_id", JsonPrimitive(itemId))
            if (annotationId.isNotEmpty()) put("annotation_id", JsonPrimitive(annotationId))
            part?.let { put("part", JsonPrimitive(it)) }
        }
        queue(CHAT, annotationId.ifEmpty { itemId }, body)
        true
    }

    fun delete(id: String) = db.transaction {
        val old = annotation(id) ?: return@transaction
        val was = pending(id).firstOrNull { it.op == PUT }
        db.exec("DELETE FROM annotations WHERE id = ?", id)
        db.exec("DELETE FROM outbox WHERE key = ?", id)
        // A put may be on its way right now, so the server is told even about a mark it should not know.
        val base = was?.body?.str("base_body") ?: old.body
        // Pawn never knew the marks of a book it does not have.
        val told = !Books.isBook(old.itemId) || books.get(old.itemId)?.linked != false
        if (told) queue(DELETE, id, mapOf("id" to JsonPrimitive(id), "item_id" to JsonPrimitive(old.itemId), "base_body" to JsonPrimitive(base)))
        index(old.itemId)
    }

    /** What the server says about a mark. One edited here meanwhile stays as it is: its edit goes up next. */
    fun putAnnotation(o: JsonObject) = db.transaction {
        val id = o.str("id") ?: return@transaction
        if (pending(id).isNotEmpty()) return@transaction
        store(id, o.str("item_id").orEmpty(), o.str("rev").orEmpty(), o.str("created_at").orEmpty(), o)
        index(o.str("item_id").orEmpty())
    }

    /**
     * The server took the edit [p]. An edit made while it travelled was written on top of what we sent, so
     * that is what the next merge compares with, not whatever the server made of it.
     */
    fun settled(p: Pending, answer: JsonObject?) = db.transaction {
        sent(p.seq)
        val body = p.body.str("body_md")
        if (body != null) for (w in pending(p.key)) {
            db.exec("UPDATE outbox SET json = ? WHERE seq = ?", w.body.with("base_body", JsonPrimitive(body)).toString(), w.seq)
        }
        answer?.let(::putAnnotation)
    }

    /** Gone on the server. One edited here since is sent again instead. */
    fun dropAnnotation(id: String) = db.transaction {
        if (pending(id).isNotEmpty()) return@transaction
        val item = annotation(id)?.itemId
        db.exec("DELETE FROM annotations WHERE id = ?", id)
        item?.let(::index)
    }

    private fun store(id: String, item: String, rev: String, created: String, json: JsonObject) = db.exec(
        "INSERT OR REPLACE INTO annotations (id, item_id, rev, created_at, json) VALUES (?, ?, ?, ?, ?)", id, item, rev, created, json.toString(),
    )

    private fun annotationJson(a: Annotation) = JsonObject(
        mapOf(
            "id" to JsonPrimitive(a.id), "item_id" to JsonPrimitive(a.itemId), "anchor" to (a.anchor?.toJson() ?: JsonNull), "body_md" to JsonPrimitive(a.body),
            "color" to JsonPrimitive(a.color), "strokes" to (a.ink?.toJson() ?: JsonNull), "ink_state" to JsonPrimitive(a.inkState),
            "answer_state" to JsonPrimitive(a.answerState), "answer_md" to JsonPrimitive(a.answer), "created_at" to JsonPrimitive(a.createdAt), "rev" to JsonPrimitive(a.rev),
        ),
    )

    // ── outbox ──

    /** The marks of [item] are no longer in Pawn. */
    internal fun forgetRevs(item: String) = annotations(item).forEach { store(it.id, item, "", it.createdAt, annotationJson(it.copy(rev = ""))) }

    /** Nothing about [item] is to be sent any more. */
    internal fun dropQueued(item: String) =
        db.exec("DELETE FROM outbox WHERE key = ? OR key IN (SELECT id FROM annotations WHERE item_id = ?) OR json LIKE ?", item, item, "%\"item_id\":\"$item\"%")

    internal fun queue(op: String, key: String, body: Map<String, JsonElement>) {
        db.exec("DELETE FROM outbox WHERE op = ? AND key = ?", op, key)
        db.exec("INSERT INTO outbox (op, key, json, error) VALUES (?, ?, ?, '')", op, key, JsonObject(body + ("op" to JsonPrimitive(op))).toString())
    }

    /** Edits to send, oldest first. */
    fun outbox(limit: Int = 100): List<Pending> = waiting("WHERE error = '' ${if (books.possible) "" else "AND NOT ($BOOKISH)"} ORDER BY seq LIMIT ?", limit)
    /** Edits that wait for a newer Pawn, which knows books. */
    fun held(): Int = if (books.possible) 0 else db.query("SELECT COUNT(*) FROM outbox WHERE $BOOKISH") { it.long(0).toInt() }.first()
    /** Edits the server refused. They stay until the user decides. */
    fun refused(): List<Pending> = waiting("WHERE error <> '' ORDER BY seq")
    fun unsent(): Int = db.query("SELECT COUNT(*) FROM outbox") { it.long(0).toInt() }.first()
    private fun pending(key: String): List<Pending> = waiting("WHERE key = ? ORDER BY seq", key)

    private fun waiting(tail: String, vararg args: Any?): List<Pending> =
        db.query("SELECT seq, op, key, json, error FROM outbox $tail", *args) { Pending(it.long(0), it.text(1), it.text(2), PawnHttp.parse(it.text(3)), it.text(4)) }

    fun sent(seq: Long) = db.exec("DELETE FROM outbox WHERE seq = ?", seq)
    fun refuse(seq: Long, why: String) = db.exec("UPDATE outbox SET error = ? WHERE seq = ?", why.ifBlank { "refused" }, seq)
    fun discardRefused() = db.transaction {
        for (p in refused()) {
            if (p.op == PUT) db.exec("DELETE FROM annotations WHERE id = ? AND rev = ''", p.key)
            if (p.op == BookStore.PUT) books.unlinked(p.key)
            sent(p.seq)
        }
    }

    /** Items a pull must not remove: they hold marks the server does not have. */
    fun itemsWithUnsent(): Set<String> =
        db.query("SELECT DISTINCT a.item_id FROM annotations a JOIN outbox o ON o.key = a.id WHERE o.op = '$PUT'") { it.text(0) }.toSet()

    // ── search ──

    internal fun index(id: String) {
        db.exec("DELETE FROM search WHERE id = ?", id)
        val notes by lazy { annotations(id).joinToString("\n") { a -> "${a.anchor?.exact.orEmpty()} ${a.body}" } }
        if (Books.isBook(id)) {
            // Not its text: that stays in the file.
            val card = books.get(id)?.card ?: return
            db.exec("INSERT INTO search (id, title, body, notes) VALUES (?, ?, '', ?)", id, card.title + "\n" + card.author, notes)
            return
        }
        val it = item(id) ?: return
        db.exec(
            "INSERT INTO search (id, title, body, notes) VALUES (?, ?, ?, ?)",
            id, listOf(it.title, it.site, it.author, it.tags.joinToString(" "), it.summary).joinToString("\n"), article(id)?.markdown.orEmpty(), notes,
        )
    }

    /** Best matches first; every word must appear, the last one may be unfinished. */
    fun search(words: String): List<Item> = byIds(searchIds(words))

    internal fun searchIds(words: String): List<String> {
        val terms = words.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        val match = terms.joinToString(" ") { "\"$it\"*" }
        return db.query("SELECT id FROM search WHERE search MATCH ? AND id NOT IN (SELECT id FROM items WHERE removed = 1) ORDER BY bm25(search, 0, 8.0, 1.0, 4.0) LIMIT 200", match) { it.text(0) }
    }

    // ── settings and secrets ──

    /** This article or book is read with nothing but its page on the screen. Only this device's business. */
    fun reduced(id: String): Boolean = meta("reduced:$id") == "1"
    fun setReduced(id: String, on: Boolean) = if (on) setMeta("reduced:$id", "1") else db.exec("DELETE FROM meta WHERE k = ?", "reduced:$id")

    fun meta(key: String): String = db.query("SELECT v FROM meta WHERE k = ?", key) { it.text(0) }.firstOrNull().orEmpty()
    fun setMeta(key: String, value: String) = db.exec("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", key, value)

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    companion object {
        const val AUDIO = "audio"
        const val PUT = "annotation.put"
        const val DELETE = "annotation.delete"
        const val CHAT = "chat.open"
        /** What only a Pawn that knows books understands. */
        private const val BOOKISH = "op IN ('${BookStore.PUT}', '$CHAT') OR json LIKE '%\"item_id\":\"${Books.PREFIX}%'"
        private val SCHEMA = listOf(
            "CREATE TABLE items (id TEXT PRIMARY KEY, rev TEXT NOT NULL, json TEXT NOT NULL, status TEXT NOT NULL, collection TEXT NOT NULL, " +
                "saved_at TEXT NOT NULL, saved_text TEXT NOT NULL DEFAULT '', saved_audio TEXT NOT NULL DEFAULT '')",
            "CREATE TABLE articles (item_id TEXT PRIMARY KEY, markdown TEXT NOT NULL, notes TEXT NOT NULL, narration TEXT NOT NULL)",
            "CREATE TABLE files (item_id TEXT NOT NULL, src TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY (item_id, src))",
            "CREATE TABLE annotations (id TEXT PRIMARY KEY, item_id TEXT NOT NULL, rev TEXT NOT NULL, created_at TEXT NOT NULL, json TEXT NOT NULL)",
            "CREATE INDEX annotations_item ON annotations (item_id)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL, key TEXT NOT NULL, json TEXT NOT NULL, error TEXT NOT NULL)",
            "CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)",
            "CREATE VIRTUAL TABLE search USING fts5(id UNINDEXED, title, body, notes, tokenize = 'unicode61 remove_diacritics 2')",
        )
    }
}
