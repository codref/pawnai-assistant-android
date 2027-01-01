package com.pawnai.reader

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.ArticleText
import com.pawnai.reader.core.Book
import com.pawnai.reader.core.Books
import com.pawnai.reader.core.Epub
import com.pawnai.reader.core.Fact
import com.pawnai.reader.core.Format
import com.pawnai.reader.core.TextAnchor
import com.pawnai.reader.core.UnreadableBook
import com.pawnai.reader.core.stops
import com.pawnai.reader.library.OpenBook
import com.pawnai.reader.page.PrintedLeaves
import com.pawnai.reader.library.Shelves
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Invented books and articles, in a vault and a folder of the bench app's own: `adb shell am start -n …/com.pawnai.reader.BookBench`. */
class BookBench : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val model = (application as ReaderApp).model
        if (intent.getBooleanExtra("time", false)) { (application as ReaderApp).model.scope.launch(Dispatchers.IO) { timing() }; return }
        (application as ReaderApp).registerActivityLifecycleCallbacks(Pen)
        val dir = File(filesDir, "invented").also { it.mkdirs() }
        // `--ez real true`: this device's own files, in the bench app's vault.
        val real = intent.getBooleanExtra("real", false)
        if (!real) Shelves.only = dir
        when (model.gate) {
            Gate.SETUP -> model.create(PASSPHRASE, "271828")
            Gate.OPEN -> Unit
            else -> { model.usePassphrase(true); model.unlock(PASSPHRASE) }
        }
        model.scope.launch {
            withContext(Dispatchers.IO) { if (dir.list().isNullOrEmpty()) fill(dir) }
            while (model.gate != Gate.OPEN) delay(200)
            model.lookForBooks(now = true)
            while (model.scanning) delay(100)
            model.write { o ->
                if (o.store.revs().isEmpty()) for (i in 0..3) {
                    o.store.putItem(PawnHttp.parse("""{"id":"b$i","rev":"1","text_rev":"1","title":"${ARTICLES[i]}","url":"https://e.example/$i","site":"e.example","author":"A. Nobody","published":"2026-12-01","status":"unread","reading_minutes":${4 + i},"saved_at":"2026-12-${28 - i}T09:00:00Z","read_pos":{"offset":${i * 9},"total":40${if (i == 1) ",\"at\":\"2026-12-29T09:00:00Z\"" else ""}}}"""))
                    o.store.putArticle("b$i", ArticleText(if (i == 0) (1..6).joinToString("\n\n") { h -> "## Part $h\n\n" + (1..9).joinToString("\n\n") { WORDS[(it + h) % WORDS.size] + " " + WORDS[(it * h) % WORDS.size] } } else "## Invented\n\nNothing to see on this page.", "", ""), "1")
                }
                val f = File(dir, "Novels/The Tide Tables.epub")
                val id = Books.idOf(f)
                if (!real && o.store.books.get(id) == null) Epub(f).use { b ->
                    o.store.books.scanned(Shelves.scan(this@BookBench)!!)
                    o.store.books.opened(f.path, id, b.card)
                    val text = Article.parse(b.markdown(1)).text
                    val at = text.indexOf("The keeper")
                    o.store.edit(Annotation("bench-mark-1", id, TextAnchor.at(text, at, text.indexOf('.', at) + 1)!!.copy(part = 1, label = "Low water"), "Compare with the log"))
                    o.store.books.setPlace(id, 1, 0, text.length)
                }
                // Two that were begun in the device's own reader.
                if (!real) o.store.books.facts(listOf(Fact(File(dir, "Novels/A Lamp for the Harbour.epub").path, "", "", "", "2026-12-28T20:00:00Z", 14, 30), Fact(File(dir, "Work/Papers/tides_of_a_small_harbour.pdf").path, "", "", "", "2026-12-27T20:00:00Z", 5, 6)))
            }
            delay(300)
            startActivity(Intent(this@BookBench, MainActivity::class.java))
            finish()
        }
    }

    /** `--ez time true`: how long this device's own files take. Sizes and times go to the log, never a name. */
    private suspend fun timing() {
        fun log(s: String) { Log.i("BookBench", s) }
        fun <T> timed(what: String, f: () -> T): T { val t = SystemClock.elapsedRealtime(); return f().also { log("$what ${SystemClock.elapsedRealtime() - t} ms") } }
        val all = timed("scan") { Shelves.scan(this) }.orEmpty()
        val facts = timed("facts") { Shelves.facts(this) }
        log("files ${all.size}, facts ${facts.size}, of them matching ${facts.count { f -> all.any { it.path == f.path } }}, with a cover ${facts.count { it.cover.isNotEmpty() }}")
        // BOOX's bookmarks are a quote and its position: do our pages lead to the same words? How far off, in letters.
        val paths = HashMap<String, String>()
        contentResolver.query(Uri.parse(BOOX + "Metadata"), arrayOf("nativeAbsolutePath", "hashTag"), null, null, null)?.use { q -> while (q.moveToNext()) q.getString(1)?.let { paths[it] = q.getString(0).orEmpty() } }
        contentResolver.query(Uri.parse(BOOX + "Bookmark"), arrayOf("quote", "position", "idString"), null, null, null)?.use { q ->
            while (q.moveToNext()) runCatching {
                val path = paths[q.getString(2).orEmpty()]?.takeIf { it.endsWith(".epub") } ?: return@runCatching
                Epub(File(path)).use { b ->
                    val page = q.getString(1).toInt() / Epub.PAGE + 1
                    var t = SystemClock.elapsedRealtime()
                    val pages = b.pages; b.stops(); val count = SystemClock.elapsedRealtime() - t
                    t = SystemClock.elapsedRealtime()
                    val at = b.seek(page); val seek = SystemClock.elapsedRealtime() - t
                    val text = b.article(at.part).text
                    val words = Regex(q.getString(0).trim().split(Regex("\\s+")).take(6).joinToString("\\s+") { Regex.escape(it) })
                    val off = words.findAll(text).map { it.range.first - at.offset }.minByOrNull { kotlin.math.abs(it) }
                    log("bookmark page $page of $pages: ${off?.let { "$it letters off" } ?: "words not in that part"}, says ${b.scale(at.part).page(at.offset)}, counted in $count ms, found in $seek ms")
                }
            }.onFailure { log("bookmark ${it.javaClass.simpleName}") }
        }
        if (intent.getBooleanExtra("pages", false)) { log("done"); finish(); return }
        for (format in Format.entries) {
            val list = all.filter { Format.of(it.path) == format }.sortedBy { it.size }
            for (i in (0 until SAMPLES).map { it * (list.size - 1) / (SAMPLES - 1) }.distinct()) {
                val f = list[i]
                val out = StringBuilder("$format ${f.size / 1_000_000} MB:")
                var t = SystemClock.elapsedRealtime()
                fun lap(what: String) { val n = SystemClock.elapsedRealtime(); out.append(" $what ${n - t}"); t = n }
                try {
                    Books.idOf(File(f.path)); lap("hash")
                    val first = OpenBook.file(this, f.path, null); lap("divide")
                    val card = first.card
                    first.close()
                    val b = OpenBook(Book("x", card), OpenBook.file(this, f.path, card)); lap("again")
                    val part = card.parts.size / 2
                    val a = b.article(part)!!; lap("text")
                    out.append(" | parts ${card.parts.size} toc ${card.toc.size} pages ${card.pages} chars ${a.text.length}")
                    if (format == Format.PDF) {
                        val text = b.pdf { p, _ -> p.text(part) }!!
                        t = SystemClock.elapsedRealtime()
                        val l = PrintedLeaves(b, text, card.parts[part].pageFrom!! - 1, 1404, 1690, 1.5f, true)
                        l.prepare(0); lap("page")
                        l.prepare(1); lap("next")
                    }
                    b.close()
                } catch (e: Exception) { out.append(" ${e.javaClass.simpleName}: ${if (e is UnreadableBook) e.message else ""}") }
                log(out.toString())
            }
        }
        log("done")
        finish()
    }

    /** A pen for adb, which has none on Android 10: `am broadcast -a com.pawnai.reader.PEN --es at x0,y0,x1,y1`, in px. */
    private object Pen : BroadcastReceiver(), Application.ActivityLifecycleCallbacks {
        private var on: Activity? = null

        override fun onReceive(c: Context, i: Intent) {
            val p = i.getStringExtra("at").orEmpty().split(',').map { it.toFloat() }
            val view = on?.window?.decorView ?: return
            val t0 = SystemClock.uptimeMillis()
            for (k in 0..STEPS) {
                val t = k / STEPS.toFloat()
                val action = when (k) { 0 -> MotionEvent.ACTION_DOWN; STEPS -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                val e = MotionEvent.obtain(
                    t0, t0 + k * 8L, action, 1, arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }),
                    arrayOf(MotionEvent.PointerCoords().apply { x = p[0] + (p[2] - p[0]) * t; y = p[1] + (p[3] - p[1]) * t; pressure = 0.5f; size = 0.1f }), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
                )
                view.dispatchTouchEvent(e)
                e.recycle()
            }
        }

        override fun onActivityResumed(a: Activity) {
            if (a !is MainActivity) return
            if (on == null) a.applicationContext.registerReceiver(this, IntentFilter("com.pawnai.reader.PEN"))
            on = a
        }
        override fun onActivityCreated(a: Activity, s: Bundle?) = Unit
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityPaused(a: Activity) = Unit
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, s: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit

        private const val STEPS = 24
    }

    private fun fill(dir: File) {
        val names = listOf("Novels" to "The Tide Tables", "Novels" to "A Lamp for the Harbour", "Work/Papers" to "Notes on Slow Machines", "Work" to "Field Guide to Quiet Networks")
        names.forEachIndexed { i, (folder, title) -> epub(File(dir, "$folder/$title.epub").apply { parentFile!!.mkdirs() }, title, listOf("Mara Quill", "Ines Vale", "", "T. Orme")[i], cover = i != 2, seed = i) }
        pdf(File(dir, "Work/Papers/tides_of_a_small_harbour.pdf"))
    }

    /** Six pages: two columns with a running head, one drawing without any text. */
    private fun pdf(file: File) {
        val doc = PdfDocument()
        for (n in 1..6) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n).create())
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; typeface = Typeface.SERIF }
            val c = page.canvas
            if (n == 4) {
                p.style = Paint.Style.STROKE
                for (i in 0..9) c.drawOval(120f + i * 14, 200f + i * 20, 470f - i * 14, 620f - i * 20, p)
            } else {
                c.drawText("Harbour Studies 12", 70f, 40f, p); c.drawText("$n", 295f, 810f, p)
                var y = 90f
                if (n == 1) { p.textSize = 22f; c.drawText("Tides of a small harbour", 70f, y, p); y += 40 }
                p.textSize = 10f
                for (x in listOf(70f, 310f)) {
                    var at = y
                    for (k in 0..3) {
                        var line = "   "
                        for (w in (WORDS[(k + n + x.toInt()) % WORDS.size] + " " + WORDS[(k * 2 + n) % WORDS.size] + " " + WORDS[(k * 3 + n + 1) % WORDS.size]).split(' ')) {
                            if (p.measureText("$line $w") > 215) { c.drawText(line, x, at, p); at += 13; line = w } else line = if (line.isBlank()) line + w else "$line $w"
                        }
                        c.drawText(line, x, at, p); at += 13
                    }
                }
            }
            doc.finishPage(page)
        }
        file.outputStream().use(doc::writeTo)
        doc.close()
    }

    private fun epub(file: File, title: String, author: String, cover: Boolean, seed: Int) {
        val chapters = listOf("Before dawn", "Low water", "The long pier", "What the keeper kept", "Slack tide", "Return")
        fun doc(body: String) = """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title/></head><body>$body</body></html>"""
        val out = LinkedHashMap<String, ByteArray>()
        out["META-INF/container.xml"] = """<container><rootfiles><rootfile full-path="OPS/b.opf"/></rootfiles></container>""".toByteArray()
        out["OPS/b.opf"] = """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>$title</dc:title><dc:creator>$author</dc:creator><dc:language>en</dc:language>${if (cover) "<meta name=\"cover\" content=\"cov\"/>" else ""}</metadata>
            <manifest>${chapters.indices.joinToString("") { "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>" }}<item id="cov" href="cover.png" media-type="image/png"/><item id="ncx" href="t.ncx" media-type="application/x-dtbncx+xml"/></manifest>
            <spine toc="ncx">${chapters.indices.joinToString("") { "<itemref idref=\"c$it\"/>" }}</spine></package>""".toByteArray()
        out["OPS/t.ncx"] = """<ncx><navMap>${chapters.withIndex().joinToString("") { (i, c) -> "<navPoint><navLabel><text>$c</text></navLabel><content src=\"c$i.xhtml\"/></navPoint>" }}</navMap></ncx>""".toByteArray()
        chapters.forEachIndexed { i, c ->
            val more = (1..14).joinToString("") { n -> "<p>${WORDS[(n + i) % WORDS.size]} ${WORDS[(n * 3 + i) % WORDS.size]} ${WORDS[(n * 5 + seed) % WORDS.size]}</p>" }
            val extra = if (i == 1) """<p>The keeper wrote down every tide, even those nobody asked about.<sup><a href="c5.xhtml#fn">1</a></sup> He called it <em>the honest book</em>.</p><img src="cover.png" alt="The pier, drawn from memory"/>""" else ""
            val note = if (i == 5) """<p id="fn">1. The first of these books is lost; the second begins in the middle of a sentence.</p>""" else ""
            out["OPS/c$i.xhtml"] = doc("<h1>$c</h1>$extra$more$note").toByteArray()
        }
        out["OPS/cover.png"] = picture(title, seed)
        ZipOutputStream(file.outputStream()).use { z -> for ((n, b) in out) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }

    private fun picture(title: String, seed: Int): ByteArray {
        val b = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(listOf(Color.rgb(20, 60, 90), Color.rgb(230, 220, 190), Color.GRAY, Color.rgb(150, 40, 30))[seed])
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (seed == 1) Color.BLACK else Color.WHITE; strokeWidth = 10f }
        for (i in 0..12) c.drawLine(0f, 400f + i * 36, 600f, 380f + i * 36 + (i * seed * 7), p)
        p.textSize = 60f
        title.split(' ').forEachIndexed { i, w -> c.drawText(w, 40f, 90f + i * 66, p) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private companion object {
        /** Of invented books only. */
        const val PASSPHRASE = "bench bench bench"
        const val SAMPLES = 12
        const val BOOX = "content://com.onyx.content.database.ContentProvider/"
        val ARTICLES = listOf("A short title", "Half read, on the web", "Saved for the train", "The last of them")
        val WORDS = listOf(
            "The water went out farther than anyone in the village remembered, and it stayed there.",
            "Boats lay on their sides like animals that had decided to sleep where they stood.",
            "Nobody rang the bell, because nobody could say what the bell would mean.",
            "On the pier the planks still held the warmth of a day that had been ordinary.",
            "She counted the steps to the light, lost the number, and began again from the door.",
            "What the instruments said was simple; what it was worth was another matter.",
            "By noon the first gulls had learned to walk between the anchors.",
        )
    }
}
