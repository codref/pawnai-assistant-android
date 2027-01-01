package com.pawnai.reader.core

import com.pawnai.assistant.sdk.HttpAnswer
import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.str
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Test

/** The store's SQL on plain SQLite. */
class JdbcDb : Db {
    private val c: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")
    private var depth = 0
    private fun bind(sql: String, args: Array<out Any?>) = c.prepareStatement(sql).apply { args.forEachIndexed { i, v -> setObject(i + 1, v) } }
    override fun exec(sql: String, vararg args: Any?) { bind(sql, args).use { it.execute() } }
    override fun <T> query(sql: String, vararg args: Any?, row: (Db.Row) -> T): List<T> = bind(sql, args).use { st ->
        st.executeQuery().use { rs ->
            val r = object : Db.Row { override fun text(i: Int) = rs.getString(i + 1).orEmpty(); override fun long(i: Int) = rs.getLong(i + 1) }
            buildList { while (rs.next()) add(row(r)) }
        }
    }
    override fun <T> transaction(block: () -> T): T {
        if (depth++ == 0) c.autoCommit = false
        var ok = false
        try { return block().also { ok = true } } finally { if (--depth == 0) { if (ok) c.commit() else c.rollback(); c.autoCommit = true } }
    }
    override fun close() = c.close()
}

/** A small Pawn: items, marks, and the server's own merge rule. */
open class FakePawn : ReaderApi(PawnHttp("http://unused"), Paired("d", "t")) {
    val items = linkedMapOf<String, String>()
    val text = mutableMapOf<String, String>()
    val images = mutableMapOf<String, ByteArray?>()
    val audio = mutableMapOf<String, ByteArray>()
    val marks = linkedMapOf<String, JsonObject>()
    val received = mutableListOf<JsonObject>()
    var during: () -> Unit = {}
    var fail: HttpFailure? = null
    var fetched = 0

    fun item(id: String, rev: String = "1", body: String = "Body of $id", more: String = "") {
        items[id] = """{"id":"$id","rev":"$rev","text_rev":"t$rev","title":"Title $id","url":"https://e.example/$id","status":"unread","saved_at":"2026-12-0$rev"$more}"""
        text[id] = body
    }
    fun mark(id: String, item: String, body: String, rev: String) {
        marks[id] = PawnHttp.parse("""{"id":"$id","item_id":"$item","anchor":{"exact":"Body","prefix":"","suffix":"","start":0,"end":4},"body_md":"$body","color":"yellow","rev":"$rev","created_at":"2026-12-01"}""")
    }

    override fun manifest(): JsonObject {
        fail?.let { throw it }
        val m = items.entries.joinToString(",") { "\"${it.key}\":\"${PawnHttp.parse(it.value).str("rev")}\"" }
        return PawnHttp.parse("""{"items":{$m},"annotations":{${marks.entries.joinToString(",") { "\"${it.key}\":\"${it.value.str("rev")}\"" }}}}""")
    }
    override fun items(ids: List<String>) = ids.mapNotNull { items[it]?.let(PawnHttp::parse) }
    override fun annotations(ids: List<String>) = ids.mapNotNull(marks::get)
    override fun changes(ops: List<JsonObject>): List<JsonObject> {
        fail?.let { throw it }
        received += ops
        val out = ops.map { op ->
            val id = op.str("id").orEmpty()
            when {
                op.str("op") == Store.PUT && op.str("item_id") !in items -> PawnHttp.parse("""{"ok":false,"code":410,"error":"the article is gone"}""")
                op.str("op") == Store.PUT -> {
                    val now = marks[id]?.str("body_md") ?: ""
                    val base = op.str("base_body").orEmpty()
                    val new = op.str("body_md").orEmpty()
                    val body = if (new == base || new == now || (new.isNotEmpty() && new in now)) now.ifEmpty { new } else if (now == base || now.isEmpty()) new else "$now|$new"
                    mark(id, op.str("item_id")!!, body, "r${received.size}")
                    JsonObject(mapOf("ok" to kotlinx.serialization.json.JsonPrimitive(true), "annotation" to marks[id]!!))
                }
                op.str("op") == Store.DELETE -> { marks.remove(id); PawnHttp.parse("""{"ok":true,"deleted":true}""") }
                else -> PawnHttp.parse("""{"ok":true}""")
            }
        }
        during(); during = {}
        return out
    }
    override fun article(id: String): JsonObject {
        fetched++
        val body = text[id] ?: throw HttpFailure(HttpFailure.Kind.STATUS, "gone", 410)
        val imgs = images.keys.joinToString(",") { "\"$it\"" }
        return PawnHttp.parse("""{"item":${items[id]},"markdown":"$body","notes":"","narration":"","images":[$imgs]}""")
    }
    override fun image(id: String, src: String, width: Int, gray: Boolean) = answer(images[src] ?: throw HttpFailure(HttpFailure.Kind.STATUS, "gone", 502))
    override fun audio(id: String) = answer(audio.getValue(id))

    private fun answer(data: ByteArray): HttpAnswer {
        val conn = object : HttpURLConnection(URL("http://unused")) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getInputStream() = ByteArrayInputStream(data)
        }
        return HttpAnswer::class.java.getDeclaredConstructor(HttpURLConnection::class.java).apply { isAccessible = true }.newInstance(conn)
    }
}

class SyncTest {
    private val dir: File = Files.createTempDirectory("sync").toFile()
    private var tick = 0
    private val store = Store(JdbcDb()) { "2026-12-30T10:00:%02dZ".format(tick++) }
    private val files = VaultFiles(dir, ByteArray(32))
    private val pawn = FakePawn()
    private val sync = Sync(store, files, pawn)
    private val anchor = TextAnchor("Body", "", " of", 0, 4)
    private fun note(id: String, body: String, item: String = "a") = Annotation(id, item, anchor, body)

    @After fun clean() { dir.deleteRecursively() }

    @Test fun `the list, the texts and the pictures come down once`() {
        pawn.item("a", body = "Alpha ![x](https://e.example/1.png)"); pawn.item("b", more = ",\"status\":\"archived\"")
        pawn.images["https://e.example/1.png"] = byteArrayOf(1, 2, 3); pawn.images["https://e.example/dead.png"] = null
        val r = sync.run()
        assertThat(r.items to r.downloaded).isEqualTo(2 to 1)
        assertThat(store.item("a")!!.onDevice).isTrue()
        assertThat(store.item("b")!!.onDevice).isFalse()
        val pic = store.files("a").getValue("https://e.example/1.png")
        assertThat(files.read("a", pic)).containsExactly(1, 2, 3)
        sync.run()
        assertThat(pawn.fetched).isEqualTo(1)
        // Changed on the server: only that one is read again, and the old text is there meanwhile.
        pawn.item("a", rev = "2", body = "Alpha two")
        sync.run()
        assertThat(store.article("a")!!.markdown).isEqualTo("Alpha two")
        assertThat(pawn.fetched).isEqualTo(2)
    }

    @Test fun `what is deleted there leaves the device, with its files`() {
        pawn.item("a"); pawn.item("b"); pawn.images["https://e.example/1.png"] = byteArrayOf(1)
        sync.run()
        assertThat(dir.listFiles()).hasSize(2)
        pawn.items.remove("a")
        assertThat(sync.run().removed).isEqualTo(1)
        assertThat(store.item("a")).isNull()
        assertThat(dir.listFiles()).hasSize(1)
        assertThat(store.search("body")).hasSize(1)
    }

    @Test fun `a server that lists nothing empties nothing`() {
        pawn.item("a"); sync.run()
        pawn.items.clear()
        assertThat(sync.run().emptyServer).isTrue()
        assertThat(store.item("a")).isNotNull()
    }

    @Test fun `offline edits go up once and settle`() {
        pawn.item("a"); sync.run()
        store.edit(note("n1", "one")); store.edit(note("n1", "one two"))
        store.setStatus("a", "read"); store.setReadPos("a", 10, 100); store.setReadPos("a", 40, 100)
        assertThat(store.annotation("n1")!!.pending).isTrue()
        assertThat(store.unsent()).isEqualTo(3)
        sync.run()
        assertThat(pawn.received.map { it.str("op") }).containsExactlyInAnyOrder(Store.PUT, "item.status", "item.read_pos")
        assertThat(store.unsent()).isZero()
        assertThat(store.annotation("n1")!!.let { it.body to it.pending }).isEqualTo("one two" to false)
        pawn.received.clear(); sync.run()
        assertThat(pawn.received).isEmpty()
    }

    @Test fun `an edit made while syncing is not lost nor doubled`() {
        pawn.item("a"); sync.run()
        store.edit(note("n1", "one"))
        pawn.during = { store.edit(store.annotation("n1")!!.copy(body = "one, more")) }
        sync.run()
        assertThat(pawn.marks.getValue("n1").str("body_md")).isEqualTo("one, more")
        assertThat(store.annotation("n1")!!.body).isEqualTo("one, more")
        assertThat(store.unsent()).isZero()
    }

    @Test fun `text changed on both sides is kept`() {
        pawn.item("a"); pawn.mark("n1", "a", "first", "r0"); sync.run()
        store.edit(store.annotation("n1")!!.copy(body = "mine"))
        pawn.mark("n1", "a", "theirs", "r9")
        sync.run()
        assertThat(store.annotation("n1")!!.body).isEqualTo("theirs|mine")
    }

    @Test fun `an edit made while the portal changed the same note keeps both`() {
        pawn.item("a"); pawn.mark("n1", "a", "first", "r0"); sync.run()
        store.edit(store.annotation("n1")!!.copy(body = "mine"))
        pawn.during = { store.edit(store.annotation("n1")!!.copy(body = "mine, more")) }
        pawn.mark("n1", "a", "theirs", "r9")
        sync.run()
        assertThat(store.annotation("n1")!!.body).contains("theirs").contains("mine, more")
        assertThat(store.unsent()).isZero()
    }

    @Test fun `deleting works before, after and during a sync`() {
        pawn.item("a"); pawn.mark("n1", "a", "x", "r0"); sync.run()
        store.delete("n1")
        store.edit(note("n2", "never sent")); store.delete("n2")
        store.edit(note("n3", "z"))
        pawn.during = { store.delete("n3") }
        sync.run()
        assertThat(pawn.marks).isEmpty()
        assertThat(store.annotations("a")).isEmpty()
        assertThat(store.unsent()).isZero()
        // Deleted in the portal.
        pawn.mark("n4", "a", "x", "r0"); sync.run()
        pawn.marks.clear(); sync.run()
        assertThat(store.annotation("n4")).isNull()
    }

    @Test fun `a note on an article deleted meanwhile stays until the user decides`() {
        pawn.item("a"); pawn.item("b"); sync.run()
        store.edit(note("n1", "precious"))
        pawn.items.remove("a")
        val r = sync.run()
        assertThat(r.refused to r.removed).isEqualTo(1 to 0)
        assertThat(store.refused().single().error).contains("gone")
        assertThat(store.annotation("n1")!!.body).isEqualTo("precious")
        assertThat(sync.run().refused).isZero() // not sent again and again
        store.discardRefused()
        assertThat(sync.run().removed).isEqualTo(1)
    }

    @Test fun `a cut network keeps the outbox, a revoked token says so`() {
        pawn.item("a"); sync.run()
        store.edit(note("n1", "x"))
        pawn.fail = HttpFailure(HttpFailure.Kind.UNREACHABLE, "no route")
        assertThatThrownBy { sync.run() }.isInstanceOf(HttpFailure::class.java)
        pawn.fail = HttpFailure(HttpFailure.Kind.STATUS, "HTTP 401", 401)
        assertThatThrownBy { sync.run() }.isInstanceOf(NotPaired::class.java)
        assertThat(store.unsent()).isEqualTo(1)
    }

    @Test fun `a requested narration comes down when it is ready`() {
        pawn.item("a"); sync.run()
        store.setMeta(Sync.wantAudio("a"), "1")
        pawn.audio["a"] = byteArrayOf(9, 9)
        sync.run()
        assertThat(store.item("a")!!.audioHere).isFalse()
        pawn.item("a", rev = "2", more = ",\"has_audio\":true,\"audio_rev\":\"s1\"")
        sync.run()
        assertThat(store.item("a")!!.savedAudio).isEqualTo("s1")
        assertThat(files.read("a", store.files("a").getValue(Store.AUDIO))).containsExactly(9, 9)
    }

    @Test fun `a full vault stops downloading by itself`() {
        pawn.item("a"); pawn.item("b"); pawn.images["https://e.example/1.png"] = ByteArray(1000)
        val r = Sync(store, files, pawn, Policy(capBytes = 500)).run()
        assertThat(r.full).isTrue()
        assertThat(r.downloaded).isEqualTo(1)
    }

    @Test fun `search finds titles, texts and notes, and takes any input`() {
        pawn.item("a", body = "Perché la crittografia"); pawn.item("b"); sync.run()
        store.edit(note("n1", "call Marco", item = "b"))
        assertThat(store.search("perche critt").map { it.id }).containsExactly("a")
        assertThat(store.search("marco").map { it.id }).containsExactly("b")
        assertThat(store.search("title b").map { it.id }).containsExactly("b")
        for (q in listOf("\"", "* OR", "a:b", "(", "", "NEAR(")) store.search(q)
    }

    @Test fun `what is removed here stays away, whatever the server sends, until it is brought back`() {
        pawn.item("a", body = "Alpha ![x](https://e.example/1.png)", more = ",\"collection\":\"PQC\""); pawn.item("b")
        pawn.images["https://e.example/1.png"] = byteArrayOf(1)
        sync.run()
        store.edit(note("n1", "mine")); store.setMeta(Sync.wantAudio("a"), "1")
        store.remove("a").forEach(files::delete)
        assertThat(dir.listFiles()).hasSize(1) // b's picture
        assertThat(store.article("a")).isNull()
        for (s in Shelf.entries - Shelf.REMOVED) assertThat(store.items(s).map { it.id }).doesNotContain("a")
        assertThat(store.items(Shelf.REMOVED).map { it.id }).containsExactly("a")
        assertThat(store.removedCount()).isEqualTo(1)
        assertThat(store.collections()).isEmpty()
        assertThat(store.search("title a")).isEmpty()
        assertThat(store.byIds(listOf("a", "b")).map { it.id }).containsExactly("b")
        assertThat(store.recentAnnotations()).isEmpty()
        // Changed there, with a narration: still nothing comes down, but the waiting mark goes up.
        val before = pawn.fetched
        pawn.audio["a"] = byteArrayOf(9)
        pawn.item("a", rev = "2", more = ",\"has_audio\":true,\"audio_rev\":\"s1\"")
        sync.run()
        assertThat(pawn.fetched).isEqualTo(before)
        assertThat(pawn.items).containsKey("a")
        assertThat(pawn.marks).containsKey("n1")
        assertThat(store.item("a")!!.removed).isTrue()
        store.restore("a"); sync.run()
        assertThat(store.item("a")!!.let { it.onDevice to it.removed }).isEqualTo(true to false)
        assertThat(store.annotations("a").map { it.id }).containsExactly("n1")
        // Deleted in Pawn: it leaves the shelf of removed ones too.
        store.remove("a").forEach(files::delete); pawn.items.remove("a"); pawn.marks.clear(); sync.run()
        assertThat(store.removedCount()).isZero()
    }

    @Test fun `an article removed while it is being fetched leaves nothing behind`() {
        val slow = object : FakePawn() {
            override fun image(id: String, src: String, width: Int, gray: Boolean) = super.image(id, src, width, gray).also { store.remove(id).forEach(files::delete) }
        }
        slow.item("a"); slow.images["https://e.example/1.png"] = byteArrayOf(1)
        Sync(store, files, slow).run()
        assertThat(store.article("a")).isNull()
        assertThat(store.item("a")!!.onDevice).isFalse()
        assertThat(dir.listFiles()).isEmpty()
    }

    @Test fun `an article kept on the list only is not fetched until it is wanted`() {
        pawn.item("a", body = "Alpha ![x](https://e.example/1.png)"); pawn.images["https://e.example/1.png"] = byteArrayOf(1)
        sync.run()
        store.edit(note("n1", "mine"))
        store.unload("a").forEach(files::delete)
        assertThat(dir.listFiles()).isEmpty()
        pawn.item("a", rev = "2", body = "Alpha two"); sync.run()
        assertThat(pawn.fetched).isEqualTo(1)
        assertThat(store.items(Shelf.UNREAD).single().let { Triple(it.id, it.onDevice, it.marks) }).isEqualTo(Triple("a", false, 1))
        assertThat(store.items(Shelf.DEVICE)).isEmpty()
        store.wanted("a"); sync.run()
        assertThat(store.article("a")!!.markdown).isEqualTo("Alpha two")
        // Unticked while it is on its way.
        store.unload("a").forEach(files::delete); store.wanted("a")
        val slow = object : FakePawn() { override fun article(id: String) = super.article(id).also { store.unload(id) } }
        slow.item("a"); slow.images["https://e.example/1.png"] = byteArrayOf(1)
        Sync(store, files, slow).download("a")
        assertThat(store.article("a")).isNull()
        assertThat(dir.listFiles()).isEmpty()
        // Removed and brought back: that is wanting it.
        store.remove("a"); store.restore("a")
        assertThat(store.item("a")!!.listOnly).isFalse()
    }

    @Test fun `sorted by reading`() {
        for ((i, id) in listOf("new", "begun", "far", "done").withIndex()) pawn.item(id, rev = "${9 - i}")
        sync.run()
        store.setReadPos("far", 80, 100); store.setStatus("done", "read"); store.setReadPos("begun", 10, 100)
        fun by(s: Sort) = store.items(Shelf.ALL, sort = s).map { it.id }
        assertThat(by(Sort.NEWEST)).containsExactly("new", "begun", "far", "done")
        assertThat(by(Sort.LAST_READ)).containsExactly("begun", "done", "far", "new")
        assertThat(by(Sort.READ_FIRST)).containsExactly("done", "far", "begun", "new")
        assertThat(by(Sort.UNREAD_FIRST)).containsExactly("new", "begun", "far", "done")
    }

    @Test fun `a vault from before removing keeps its articles`() {
        val db = JdbcDb()
        Store(db) { "" }.putItem(PawnHttp.parse("""{"id":"a","rev":"1","status":"unread"}"""))
        for (t in listOf("books", "shelf")) db.exec("DROP TABLE $t")
        db.exec("ALTER TABLE items DROP COLUMN list_only"); db.exec("ALTER TABLE items DROP COLUMN removed"); db.exec("PRAGMA user_version = 1")
        assertThat(Store(db) { "" }.items(Shelf.ALL).map { it.id }).containsExactly("a")
    }

    @Test fun `each document remembers whether only its page is shown`() {
        pawn.item("a"); pawn.item("b"); sync.run()
        assertThat(store.reduced("a")).isFalse
        store.setReduced("a", true); store.setReduced("b", true); store.setReduced("book:1", true)
        store.setReduced("b", false)
        assertThat(listOf("a", "b", "book:1").map(store::reduced)).containsExactly(true, false, true)
        assertThat(store.unsent()).isZero // no business of Pawn's
        store.remove("a")
        assertThat(store.reduced("a")).isFalse
    }

    @Test fun `shelves`() {
        pawn.item("a"); pawn.item("b", more = ",\"collection\":\"PQC\""); sync.run()
        store.setStatus("a", "read"); store.edit(note("n1", "x", item = "b"))
        assertThat(store.items(Shelf.UNREAD).map { it.id }).containsExactly("b")
        assertThat(store.items(Shelf.READ).map { it.id }).containsExactly("a")
        assertThat(store.items(Shelf.ANNOTATED).map { it.id }).containsExactly("b")
        assertThat(store.collections()).containsExactly("PQC" to 1)
        store.forgetArticle("b").forEach(files::delete)
        assertThat(store.items(Shelf.DEVICE).map { it.id }).containsExactly("a")
        assertThat(store.annotations("b")).hasSize(1)
    }
}
