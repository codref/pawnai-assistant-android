package com.pawnai.reader.core

import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.str
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Test

/** A Pawn that knows books, unless told it does not. */
class BookPawn : FakePawn() {
    var knows = true
    val books = linkedMapOf<String, MutableMap<Int, String>>()
    val puts = mutableListOf<Int>()
    var cutAfter = Int.MAX_VALUE

    override fun manifest(): JsonObject {
        val m = super.manifest()
        return if (!knows) m else JsonObject(m + ("books" to JsonObject(books.keys.associateWith { JsonPrimitive("1") })))
    }
    override fun changes(ops: List<JsonObject>): List<JsonObject> {
        for (op in ops) {
            val id = op.str("item_id").orEmpty()
            if (!knows) check(!Books.isBook(id)) { "an old server got $op" }
            if (op.str("op") == BookStore.PUT) { books.getOrPut(id) { mutableMapOf() }; items[id] = "{}" }
        }
        return super.changes(ops).also { items.keys.removeAll(books.keys) }
    }
    override fun bookParts(id: String) = books[id]?.mapValues { Books.textHash(it.value) } ?: throw HttpFailure(HttpFailure.Kind.STATUS, "gone", 410)
    override fun putBookPart(id: String, part: Int, markdown: String, pageStarts: List<Int>) {
        if (puts.size >= cutAfter) { cutAfter = Int.MAX_VALUE; throw HttpFailure(HttpFailure.Kind.LOST, "cut", 0) }
        puts += part
        books.getValue(id)[part] = markdown
    }
    fun ops() = received.map { it.str("op") }
}

class BookStoreTest {
    private val dir: File = Files.createTempDirectory("books").toFile()
    private var tick = 0
    private val db = JdbcDb()
    private val store = Store(db) { "2026-12-30T10:%02d:%02dZ".format(tick / 60, tick++ % 60) }
    private val pawn = BookPawn()
    private val sync = Sync(store, VaultFiles(File(dir, "v"), ByteArray(32)), pawn) { b -> Epub(File(b.path), b.card) }
    private val file = TestBook.write(File(dir, "tides.epub"))
    private val id = Books.idOf(file)

    @After fun clean() { dir.deleteRecursively() }

    private fun found(vararg f: File) = f.map { Found(it.path, it.length(), it.lastModified()) }
    private fun open(): Book { store.books.scanned(found(file)); return store.books.opened(file.path, id, Epub(file).use { it.card }) }
    private fun mark(n: String, body: String = "") = Annotation(n, id, TextAnchor("Second chapter", "", "", 4, 18, part = 1, label = "Two"), body)

    @Test fun `reading a book tells Pawn nothing`() {
        open()
        store.books.setPlace(id, 1, 10, 40)
        assertThat(store.unsent()).isZero
        sync.run()
        assertThat(pawn.received).isEmpty()
        assertThat(store.books.get(id)!!.share).isBetween(0.3f, 0.95f)
        assertThat(store.books.get(id)!!.part).isEqualTo(1)
    }

    @Test fun `the first mark brings the card, then the mark, then the text`() {
        open()
        store.edit(mark("m1", "why"))
        val r = sync.run()
        assertThat(pawn.ops()).containsExactly(BookStore.PUT, Store.PUT)
        assertThat(pawn.puts).containsExactly(0, 1, 2)
        assertThat(pawn.books[id]!![1]).contains("Second chapter")
        assertThat(r.refused).isZero
        assertThat(store.books.unsent()).isEmpty()
        assertThat(store.annotation("m1")!!.pending).isFalse
        store.edit(mark("m2"))
        store.books.setPlace(id, 0, 1, 40)
        sync.run()
        assertThat(pawn.ops().drop(2)).containsExactlyInAnyOrder(Store.PUT, "item.read_pos")
        assertThat(pawn.puts).hasSize(3)
    }

    @Test fun `text cut off on its way goes on where it stopped`() {
        open()
        store.edit(mark("m1"))
        pawn.cutAfter = 1
        assertThatThrownBy { sync.run() }.isInstanceOf(HttpFailure::class.java)
        sync.run()
        assertThat(pawn.puts).containsExactly(0, 1, 2)
    }

    @Test fun `an older Pawn is not sent what it does not know`() {
        pawn.knows = false
        pawn.item("a")
        open()
        store.edit(mark("m1", "kept"))
        store.discuss(id)
        sync.run()
        store.edit(Annotation("x", "a", TextAnchor("Body", "", " of", 0, 4)))
        sync.run()
        assertThat(pawn.ops()).containsExactly(Store.PUT)
        assertThat(store.held()).isEqualTo(3)
        assertThat(store.annotations(id)).hasSize(1)
        pawn.knows = true
        sync.run()
        assertThat(pawn.ops().drop(1)).containsExactly(BookStore.PUT, Store.PUT, Store.CHAT)
        assertThat(pawn.puts).hasSize(3)
    }

    @Test fun `a book deleted in Pawn keeps its marks here`() {
        open()
        store.edit(mark("m1", "mine"))
        sync.run()
        pawn.books.clear(); pawn.marks.clear()
        sync.run(); sync.run()
        assertThat(store.annotations(id).map { it.body }).containsExactly("mine")
        assertThat(store.books.get(id)!!.linked).isFalse
        assertThat(pawn.ops()).hasSize(2)
        // Another mark brings the book back, with all of them.
        store.edit(mark("m2", "again"))
        sync.run()
        assertThat(pawn.marks.keys).containsExactlyInAnyOrder("m1", "m2")
        assertThat(pawn.puts).hasSize(6)
    }

    @Test fun `a mark deleted in the portal goes here too`() {
        open()
        store.edit(mark("m1"))
        sync.run()
        pawn.marks.remove("m1")
        sync.run()
        assertThat(store.annotations(id)).isEmpty()
    }

    @Test fun `a book kept out of Pawn sends nothing until it is let in`() {
        open()
        store.books.keepOut(id, true)
        store.edit(mark("m1", "secret"))
        store.edit(mark("m2", "gone"))
        store.delete("m2")
        assertThat(store.discuss(id)).isFalse
        sync.run()
        assertThat(pawn.received).isEmpty()
        assertThat(store.annotations(id)).hasSize(1)
        store.books.keepOut(id, false)
        sync.run()
        assertThat(pawn.marks.keys).containsExactly("m1")
        // Out again: what Pawn has stays there, and nothing here is lost.
        store.edit(mark("m3"))
        store.books.keepOut(id, true)
        store.edit(mark("m1", "changed here"))
        sync.run()
        assertThat(pawn.marks.keys).containsExactly("m1")
        assertThat(store.annotations(id).map { it.body }).containsExactlyInAnyOrder("changed here", "")
    }

    @Test fun `a chat about a mark follows the mark, also after another edit`() {
        open()
        store.edit(mark("m1", "a"))
        store.discuss(id, "m1", 1)
        store.edit(mark("m1", "b"))
        sync.run()
        assertThat(pawn.ops()).containsExactly(BookStore.PUT, Store.PUT, Store.CHAT)
        assertThat(pawn.received.last().str("annotation_id")).isEqualTo("m1")
    }

    @Test fun `a book Pawn knows from before is linked on opening`() {
        pawn.books[id] = mutableMapOf()
        pawn.mark("p", id, "from the portal", "r1")
        sync.run()
        assertThat(open().linked).isTrue
        assertThat(store.annotations(id).map { it.body }).containsExactly("from the portal")
        sync.run()
        assertThat(pawn.puts).hasSize(3)
    }

    @Test fun `files are found, moved, changed and lost`() {
        val pdf = File(dir, "sub/Low_water.pdf").apply { parentFile.mkdirs(); writeText("pdf") }
        store.books.scanned(found(file, pdf))
        assertThat(store.books.volumes(DeviceShelf.ALL).map { it.title }).containsExactlyInAnyOrder("tides", "Low water")
        assertThat(store.books.volumes(DeviceShelf.RECENT)).isEmpty() // the first scan is not news
        open().also { store.books.scanned(found(file, pdf)) }
        store.edit(mark("m1"))
        val copy = File(dir, "copy.epub").also { file.copyTo(it) }
        val moved = File(dir, "sub/tides.epub").also { file.copyTo(it); it.setLastModified(file.lastModified()) }
        store.books.scanned(found(moved, pdf, copy))
        assertThat(store.books.get(id)!!.path).isEqualTo(moved.path)
        assertThat(store.books.volumes(DeviceShelf.RECENT).map { it.name }).contains("copy.epub")
        store.books.opened(copy.path, id, store.books.get(id)!!.card)
        assertThat(store.books.volumes(DeviceShelf.EPUB)).hasSize(1) // two copies, one book
        assertThat(store.books.volumes(DeviceShelf.PDF, File(dir, "sub").path)).hasSize(1)
        assertThat(store.books.search("tide quill").map { it.id }).containsExactly(id)
        assertThat(store.books.search("low wat").map { it.name }).containsExactly("Low_water.pdf")
        assertThat(store.books.search("second chapter").map { it.id }).containsExactly(id)
        store.books.scanned(found(pdf))
        val lost = store.books.volumes(DeviceShelf.MARKED).single()
        assertThat(lost.here).isFalse
        assertThat(lost.title).isEqualTo("The Tide Tables")
    }

    @Test fun `home lists the last thing that happened to each document`() {
        pawn.item("a"); pawn.item("b")
        sync.run()
        open()
        store.setReadPos("a", 5, 10)
        store.books.setPlace(id, 0, 1, 10)
        store.edit(mark("m1")); store.edit(mark("m2"))
        val pdf = File(dir, "new.pdf").apply { writeText("x") }
        store.books.scanned(found(file, pdf))
        store.books.facts(listOf(Fact(pdf.path, "Low Water", "I. Vale", "", "", 0, 0)))
        val lines = store.activity().map { Triple(it.what, it.item?.id ?: it.volume!!.title, it.count) }
        assertThat(lines).containsExactly(Triple(Act.FOUND, "Low Water", 0), Triple(Act.MARKED, "The Tide Tables", 2), Triple(Act.READ, "a", 0), Triple(Act.SAVED, "b", 0))
        store.books.scanned((1..50).map { Found("/x/new/$it.pdf", 9, 9) })
        assertThat(store.activity().count { it.what == Act.FOUND }).isEqualTo(6)
    }

    @Test fun `a vault from before books opens and keeps its articles`() {
        pawn.item("a"); sync.run()
        for (t in listOf("books", "shelf")) db.exec("DROP TABLE $t")
        db.exec("PRAGMA user_version = 3")
        val again = Store(db) { "2026-12-31T00:00:00Z" }
        assertThat(again.items(Shelf.ALL)).hasSize(1)
        assertThat(again.books.fileCount()).isZero
    }

    private fun device(page: Int, pages: Int, at: String) = store.books.facts(listOf(Fact(file.path, "Tides", "", "", at, page, pages)))

    @Test fun `a book begun in the device's own reader opens where it was left`() {
        store.books.scanned(found(file))
        device(91, 462, "2026-11-02T20:00:00Z")
        val b = open()
        assertThat(b.resume).isEqualTo(Elsewhere("2026-11-02T20:00:00Z", 91, 462))
        assertThat(store.books.volume(id)!!.share).isEqualTo(0.194f)
        // Read on here: from now on the place here counts, on the shelf too.
        store.books.setPlace(id, 1, 10, 40, 0.5f)
        assertThat(store.books.get(id)!!.resume).isNull()
        assertThat(store.books.volume(id)!!.share).isEqualTo(0.5f)
        // Then read on there again.
        device(300, 462, "2027-01-02T20:00:00Z")
        assertThat(store.books.get(id)!!.resume!!.page).isEqualTo(300)
        assertThat(store.books.volume(id)!!.share).isEqualTo(0.647f)
        // Only opened there, at the same place: nothing to take over.
        device(232, 462, "2027-01-03T20:00:00Z")
        assertThat(store.books.get(id)!!.resume).isNull()
    }

    @Test fun `places lost to an opening at the first page come back`() {
        open()
        store.books.setPlace(id, 0, 0, 40)
        store.books.setView(id, "page:0")
        for (c in listOf("device_page", "device_pages")) db.exec("ALTER TABLE shelf DROP COLUMN $c")
        db.exec("UPDATE shelf SET device_share = 194, device_read = '2026-11-02T20:00:00Z'")
        db.exec("PRAGMA user_version = 4")
        val again = Store(db) { "2026-12-31T00:00:00Z" }
        assertThat(again.books.volume(id)!!.share).isEqualTo(0.194f)
        again.books.facts(listOf(Fact(file.path, "", "", "", "2026-11-02T20:00:00Z", 91, 462)))
        val b = again.books.get(id)!!
        assertThat(b.resume!!.page).isEqualTo(91)
        assertThat(b.view).isEmpty()
        // One that was read on here keeps its place.
        again.books.setPlace(id, 1, 10, 40)
        db.exec("PRAGMA user_version = 4")
        for (c in listOf("device_page", "device_pages")) db.exec("ALTER TABLE shelf DROP COLUMN $c")
        assertThat(Store(db) { "2026-12-31T00:00:00Z" }.books.get(id)!!.part).isEqualTo(1)
    }
}
