package com.pawnai.reader.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pawnai.reader.AppModel
import com.pawnai.reader.Screen
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.Book
import com.pawnai.reader.core.BookToc
import com.pawnai.reader.core.Edit
import com.pawnai.reader.core.Epub
import com.pawnai.reader.core.Format
import com.pawnai.reader.core.Kind
import com.pawnai.reader.core.Marker
import com.pawnai.reader.core.PdfBook
import com.pawnai.reader.core.Place
import com.pawnai.reader.core.Scale
import com.pawnai.reader.core.share
import com.pawnai.reader.core.Elsewhere
import com.pawnai.reader.library.OpenBook
import com.pawnai.reader.page.Geometry
import com.pawnai.reader.page.Leaves
import com.pawnai.reader.page.PageView
import com.pawnai.reader.page.PrintedLeaves
import com.pawnai.reader.page.Typesetter
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.IconButton
import com.pawnai.reader.ui.paper.Meter
import com.pawnai.reader.ui.paper.Nothing
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperBar
import com.pawnai.reader.ui.paper.PaperButton
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.Sheet
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.Toggle
import com.pawnai.reader.ui.paper.Turner
import com.pawnai.reader.ui.paper.tap
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A place left by a jump, and its page. */
private class Left(val place: Place, val page: Int)

private enum class Over { NONE, CONTENTS, LETTERS, PAWN, NOTE, LINK, FOOTNOTE }

/** One part of the book, set in the current size. */
private class Chapter(val part: Int, val leaves: Leaves, val scale: Scale)

/** The end of a part, wherever that is. */
private const val END = Int.MAX_VALUE

/** A book of this device. Its parts are laid out one at a time; turning past the end of one opens the next. */
@Composable
fun BookScreen(model: AppModel, at: Screen.Book) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    var open by remember(at.key) { mutableStateOf<OpenBook?>(null) }
    /** As the store has it now: linked, kept out. */
    var book by remember(at.key) { mutableStateOf<Book?>(null) }
    var error by remember(at.key) { mutableStateOf("") }
    /** Where to go: set by whatever moves farther than a page. */
    var goal by remember(at.key) { mutableStateOf<Place?>(null) }
    /** The page of a PDF meant by it: pages without text share their place with the next one. */
    var sheet by remember(at.key) { mutableStateOf<Int?>(null) }
    var chapter by remember(at.key) { mutableStateOf<Chapter?>(null) }
    var page by remember(at.key) { mutableIntStateOf(0) }
    /** The place in the open part: it stays when the text size changes. */
    var place by remember(at.key) { mutableStateOf(Place(0, 0)) }
    /** Where the last jump led, anywhere on the page: a page that is still finding its size is set for it again. */
    var aim by remember(at.key) { mutableStateOf<Place?>(null) }
    /** A PDF as text set for this panel, instead of its printed pages. */
    var asText by remember(at.key) { mutableStateOf(false) }
    /** The page on its way: a printed one is drawn first. */
    var coming by remember(at.key) { mutableStateOf<Int?>(null) }
    /** Places left by a jump, to come back to. */
    val trail = remember(at.key) { ArrayDeque<Left>() }
    var trailed by remember(at.key) { mutableIntStateOf(0) }
    var since by remember(at.key) { mutableIntStateOf(0) }
    var marks by remember(at.key) { mutableStateOf<List<Annotation>>(emptyList()) }
    var over by remember { mutableStateOf(Over.NONE) }
    /** The way through the book is open, over the page; and it already left the place it was opened at. */
    var guide by remember(at.key) { mutableStateOf(false) }
    var hopped by remember(at.key) { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var footnote by remember { mutableStateOf("") }
    var slip by remember(at.key) { mutableStateOf<Annotation?>(null) }
    var picking by remember { mutableStateOf(false) }
    var writeOnly by remember { mutableStateOf(false) }
    var erasing by remember { mutableStateOf(false) }
    /** Only the page and a thin line: kept for each book. [shown]: the controls lie over that page for a moment. */
    var reduced by remember(at.key) { mutableStateOf(false) }
    var shown by remember(at.key) { mutableStateOf(false) }
    var ghosts by remember { mutableStateOf(false) }
    val view = remember(at.key) { PageView(context, model.epd, model.fonts) }

    LaunchedEffect(at.key) {
        try {
            val o = model.openBook(at.key)
            // Before the first page is set, or it would be set twice.
            reduced = model.reduced(o.book.id)
            open = o
            marks = model.annotations(o.book.id)
            book = model.book(o.book.id)
            asText = o.book.view == "text"
            val a = marks.firstOrNull { it.id == at.annotation }?.anchor
            // "page:12" is the printed page last read, from 0.
            val mine = o.book.view.substringAfter("page:", "").toIntOrNull()
            val there = o.book.resume?.takeIf { a == null }
            if (there != null) {
                // Read on in the device's own reader: there it goes on. The place here stays one tap away.
                val n = o.pageOf(there.page, there.pages)
                if (o.book.readAt.isNotEmpty()) { trail += Left(Place(o.book.part, o.book.offset), mine?.plus(1) ?: o.near(o.book.part, o.book.offset)); trailed = trail.size }
                sheet = (n - 1).takeIf { o.card.format == Format.PDF }
                goal = o.seek(n)
                if (n > 1) model.toast = "Page $n, where you left it in BOOX's reader"
                return@LaunchedEffect
            }
            val page = a?.pdfPage ?: mine?.takeIf { a == null }
            sheet = page
            goal = if (page != null) o.follow(PdfBook.SCHEME + page) else if (a?.part != null) Place(a.part!!, a.start) else Place(o.book.part, o.book.offset)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = OpenBook.why(e)
        }
    }
    val opened = open
    DisposableEffect(opened) { onDispose { opened?.let { o -> model.scope.launch { o.close() } } } }
    LaunchedEffect(opened, model.revision) {
        val id = opened?.book?.id ?: return@LaunchedEffect
        marks = model.annotations(id)
        book = model.book(id) ?: return@LaunchedEffect
    }

    /** The page of the whole book that is open. */
    fun number(c: Chapter, o: OpenBook): Int = when {
        c.leaves is PrintedLeaves -> c.leaves.first + page + 1
        c.part == o.card.parts.size - 1 && page == c.leaves.count - 1 -> o.pages
        else -> c.scale.page(place.offset.coerceIn(0, (c.leaves.total - 1).coerceAtLeast(0)))
    }.coerceIn(1, o.pages)

    fun save() {
        val c = chapter ?: return
        val id = opened?.book?.id ?: return
        val far = share(number(c, opened), opened.pages)
        val total = c.leaves.total
        val offset = if (page == c.leaves.count - 1) total else place.offset
        val printed = (c.leaves as? PrintedLeaves)?.takeIf { !asText }?.let { "page:${it.first + page}" }
        model.write(refresh = false) { it.store.books.setPlace(id, c.part, offset, total, far); if (printed != null) it.store.books.setView(id, printed) }
    }

    fun open(c: Chapter, to: Int) { page = to; place = Place(c.part, c.leaves.offset(to)); aim = null; save() }

    /** Before another view or text size: the page's first line stays on the page, wherever on it the jump led to. */
    fun settle() { chapter?.takeIf { aim != null }?.let { c -> place = Place(c.part, c.leaves.offset(page)); aim = null } }

    fun turn(by: Int) {
        val c = chapter ?: return
        val o = opened ?: return
        if (goal != null) return // still on the way to another part
        slip = null
        if (!guide) shown = false
        // Reading on from there: the way back is no longer wanted.
        if (trailed > 0 && ++since > 4) { trail.clear(); trailed = 0 }
        val next = (coming ?: page) + by
        when {
            next in 0 until c.leaves.count -> if ((c.leaves as? PrintedLeaves)?.ready(next) != false) { coming = null; open(c, next) } else coming = next
            next < 0 && c.part > 0 -> goal = Place(c.part - 1, END)
            next > 0 && c.part < o.card.parts.size - 1 -> goal = Place(c.part + 1, 0)
            // Past the end: there is nothing more to read, so what else can be done comes up.
            next > 0 -> shown = true
        }
    }

    fun jump(to: Place, page: Int? = null) {
        val c = chapter ?: return
        // Trying places from the guide is one move: the way back leads to where it was opened.
        if (!guide || !hopped) { trail += Left(place, number(c, opened ?: return)); trailed = trail.size }
        hopped = guide
        since = 0; slip = null; sheet = page; goal = to
    }
    fun back() {
        val l = trail.removeLastOrNull() ?: return
        trailed = trail.size; slip = null; hopped = false
        if (!guide) shown = false
        sheet = (l.page - 1).takeIf { opened?.card?.format == Format.PDF }
        goal = l.place
    }
    /** To a page of the whole book. */
    fun go(n: Int) { val o = opened ?: return; scope.launch { o.seek(n)?.let { jump(it, (n - 1).takeIf { o.card.format == Format.PDF }) } } }
    fun go(t: BookToc) { val o = opened ?: return; scope.launch { jump((if (t.anchor.isEmpty()) null else o.follow(t.anchor)) ?: Place(t.part, 0), t.anchor.substringAfter(PdfBook.SCHEME, "").toIntOrNull()) } }
    fun guide(on: Boolean) { slip = null; guide = on; hopped = false; shown = on }
    fun reduce(on: Boolean) {
        val id = opened?.book?.id ?: return
        guide(false)
        settle()
        reduced = on
        ghosts = true
        model.reduce(id, on)
    }
    // Whatever comes up over the page takes the place of the controls.
    LaunchedEffect(over, slip) { if (over != Over.NONE || slip != null) shown = false }
    LaunchedEffect(chapter) { if (ghosts) { delay(200); ghosts = false; model.epd.clean(view) } }
    BackHandler(trailed > 0) { back() }
    BackHandler(reduced && shown) { shown = false }
    BackHandler(guide) { guide(false) }
    BackHandler(over != Over.NONE) { over = Over.NONE }

    DisposableEffect(at.key) {
        onDispose { model.onTurn = null; view.host = null; model.syncSoon(1_500) }
    }
    model.onTurn = ::turn
    view.host = object : PageView.Host {
        override fun turn(by: Int) = turn(by)
        override fun edit(e: Edit) {
            if (book?.linked == false && book?.keptOut == false && e is Edit.Put) {
                // Said once, when it happens: from now on Pawn knows this book.
                model.toast = if (model.paired) "Linked to Pawn: your marks and the book's text go there" else "Marked. It goes to Pawn once this reader is paired"
                book = book?.copy(linked = true)
            }
            model.edit(e)
            marks = if (e is Edit.Put) marks.filter { it.id != e.annotation.id } + e.annotation else marks.filter { it.id != (e as Edit.Drop).id }
        }
        override fun open(annotation: String) { note = annotation; over = Over.NOTE }
        override fun slip(note: Annotation) { slip = note; picking = false; erasing = false }
        override fun link(href: String) {
            if (href.startsWith(PdfBook.SCHEME)) { scope.launch { opened?.follow(href)?.let { jump(it, href.removePrefix(PdfBook.SCHEME).toIntOrNull()) } }; return }
            if (!href.startsWith(Epub.SCHEME)) { link = href; over = Over.LINK; return }
            scope.launch {
                link = href
                footnote = opened?.note(href).orEmpty()
                if (footnote.isNotEmpty()) over = Over.FOOTNOTE else opened?.follow(href)?.let(::jump)
            }
        }
        override fun middle() { if (guide) guide(false) else if (reduced) shown = !shown }
        override fun touched() = model.touched()
    }

    Box(Modifier.fillMaxSize().background(Paper.Sheet)) {
        val now = chapter
        ReadingFrame(
            reduced, shown,
            bar = {
                PaperBar(opened?.card?.title?.ifBlank { null } ?: "Book", onBack = { model.go(Screen.Vault) }) {
                    IconButton(Icon.Pen, "Handwriting only", invert = true, on = writeOnly) { shown = false; writeOnly = !writeOnly; erasing = false; picking = false }
                    IconButton(Icon.Eraser, "Eraser", invert = true, on = erasing) { shown = false; erasing = !erasing; writeOnly = false; picking = false }
                    IconButton(Icon.Slip, "Post-it: then touch a line", invert = true, on = picking, enabled = chapter?.leaves?.article?.text?.isNotBlank() != false) { shown = false; picking = !picking; erasing = false; writeOnly = false }
                    IconButton(Icon.Undo, "Undo the last mark", invert = true) { slip = null; view.undo() }
                    IconButton(if (book?.keptOut == true) Icon.KeptOut else if (book?.linked == true) Icon.Linked else Icon.Chat, "This book and Pawn", invert = true) { over = Over.PAWN }
                    if (opened?.card?.format == Format.PDF) IconButton(if (asText) Icon.Sheet else Icon.Letters, if (asText) "Printed page" else "As text", invert = true, enabled = chapter?.leaves?.article?.text?.isNotBlank() == true) {
                        slip = null; shown = false
                        asText = !asText
                        opened.let { o -> val v = if (asText) "text" else ""; model.write(refresh = false) { it.store.books.setView(o.book.id, v) } }
                    }
                    IconButton(Icon.Settings, "Text and page", invert = true) { settle(); over = Over.LETTERS }
                    IconButton(Icon.Contents, "Contents", invert = true) { over = Over.CONTENTS }
                    IconButton(if (reduced) Icon.Full else Icon.Reduce, if (reduced) "Full view" else "Reduce the view", invert = true, enabled = opened != null) { reduce(!reduced) }
                }
            },
            foot = {
                val c = chapter
                if (c != null && opened != null) {
                    val n = number(c, opened)
                    Meter(share(n, opened.pages), Modifier.height(5.dp))
                    val title = opened.card.parts[c.part].title
                    val inside = if (c.leaves is PrintedLeaves || c.leaves.count < 2) title else "${page + 1} OF ${c.leaves.count}" + if (title.isBlank()) " HERE" else " IN $title"
                    // The buttons go on into the next part: only the ends of the book stop them.
                    val first = c.part == 0 && page == 0
                    val last = c.part == opened.card.parts.size - 1 && page == c.leaves.count - 1
                    Turner(
                        if (first) 0 else 1, if (last) (if (first) 1 else 2) else 3, middle = "PAGE $n / ${opened.pages}    ${percent(n, opened.pages)}", under = inside.uppercase(),
                        open = guide, onMiddle = { guide(!guide) },
                        back = if (trailed > 0) "To ${trail.last().page}" to ::back else null, onTurn = ::turn,
                    )
                }
            },
            line = {
                if (now != null && opened != null) ThinLine(
                    number(now, opened), opened.pages,
                    listOfNotNull(
                        toolSign(writeOnly, erasing, picking) { writeOnly = false; erasing = false; picking = false },
                        if (trailed > 0) Sign(Icon.Undo, "TO ${trail.last().page}") { back() } else null,
                    ),
                ) { guide(true) }
            },
            navigator = if (!guide || now == null || opened == null) null else ({
                Guide(
                    opened, now, page, number(now, opened), marks, book?.elsewhere, Modifier,
                    onPage = ::go, onToc = ::go, onPlace = ::jump, onLeaf = { turn(it - page) }, onContents = { guide(false); over = Over.CONTENTS }, onClose = { guide(false) },
                )
            }),
        ) {
            val style = model.prefs.style
            val g = Geometry(constraints.maxWidth, constraints.maxHeight, density, style)
            fun trim(ready: LinkedHashMap<Int, Chapter>, part: Int) { while (ready.size > 3) ready.remove(ready.keys.first { k -> k != part && k != chapter?.part }) }
            /** Parts already set in this size: the open one and what is beside it. */
            val ready = remember(opened, style, asText, g.width, g.height) { LinkedHashMap<Int, Chapter>() }
            suspend fun set(o: OpenBook, part: Int): Chapter? = ready[part] ?: run {
                val a = o.article(part) ?: return null
                // A scan has no text to set: its pages are shown as they are.
                if (o.card.format == Format.PDF && (!asText || a.text.isBlank())) {
                    val text = o.pdf { f, _ -> f.text(part) } ?: return null
                    val scale = o.scale(part) ?: return null
                    return@run Chapter(part, PrintedLeaves(o, text, o.card.parts[part].pageFrom!! - 1, g.width, g.height, density, style.marginRight), scale).also { ready[part] = it; trim(ready, part) }
                }
                val sizes = o.sizes(a.blocks.filter { it.kind == Kind.IMAGE }.map { it.src })
                val laid = withContext(Dispatchers.Default) { Typesetter(model.fonts).lay(a, g, style, o.card.lang) { sizes[it] } }
                if (laid.pages.isEmpty()) return null
                Chapter(part, laid, o.scale(part) ?: return null).also { ready[part] = it; trim(ready, part) }
            }
            suspend fun show(o: OpenBook, c: Chapter, offset: Int) {
                val a = c.leaves.article
                val meant = sheet?.let { n -> (c.leaves as? PrintedLeaves)?.let { n - it.first } }?.takeIf { it in 0 until c.leaves.count }
                sheet = null
                val to = meant ?: if (offset >= c.leaves.total) c.leaves.count - 1 else c.leaves.pageOf(offset)
                (c.leaves as? PrintedLeaves)?.prepare(to)
                if (chapter !== c) {
                    view.marker = marker(a, o, c.part)
                    view.picture = { src -> o.picture(src, g.textWidth) }
                }
                coming = null
                page = to
                place = Place(c.part, if (offset >= c.leaves.total || c.leaves is PrintedLeaves) c.leaves.offset(to) else offset)
                chapter = c
            }
            LaunchedEffect(goal, ready) {
                val o = opened ?: return@LaunchedEffect
                val to = goal
                // Another size: the same place, set again. Printed pages by their number, for some have no text to be found by.
                if (to == null) (chapter?.leaves as? PrintedLeaves)?.let { sheet = it.first + page }
                val want = to ?: if (chapter != null && ready.values.none { it === chapter }) aim ?: place else return@LaunchedEffect
                try {
                    var part = want.part.coerceIn(0, o.card.parts.size - 1)
                    // A part of pictures only that cannot be shown is passed over.
                    val step = if (want.offset == END) -1 else 1
                    var c = set(o, part)
                    while (c == null && part + step in o.card.parts.indices) { part += step; c = set(o, part) }
                    c?.let { show(o, it, want.offset) } ?: run { error = "There is nothing to read in this book." }
                    goal = null
                    if (to != null) aim = to
                    if (aim != null) save()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = OpenBook.why(e)
                }
            }
            // A printed page is drawn before it is shown, and the ones beside it after that.
            LaunchedEffect(chapter, coming, page) {
                val c = chapter ?: return@LaunchedEffect
                val sheets = c.leaves as? PrintedLeaves ?: return@LaunchedEffect
                try {
                    val to = coming
                    if (to != null) { sheets.prepare(to); coming = null; open(c, to) } else { sheets.prepare(page + 1); sheets.prepare(page - 1) }
                } catch (e: IOException) { error = OpenBook.why(e) }
            }
            // What is beside it now, so that turning into it does not wait.
            LaunchedEffect(chapter, ready) {
                val o = opened ?: return@LaunchedEffect
                val here = chapter?.part ?: return@LaunchedEffect
                for (n in listOf(here + 1, here - 1)) if (n in o.card.parts.indices) try { set(o, n) } catch (e: IOException) { return@LaunchedEffect }
            }
            val c = chapter
            if (error.isNotEmpty()) Nothing("Not readable", error)
            else if (c == null) Nothing(if (opened == null) "Opening" else "Setting the page", if (opened == null) "The first time, the whole book is read once. That takes a moment." else opened.card.title)
            else AndroidView({ view }, Modifier.fillMaxSize()) { v ->
                v.writeOnly = writeOnly
                v.erasing = erasing
                v.picking = picking
                v.marker?.wide = model.prefs.wideNotes
                v.cleanEvery = model.prefs.cleanEvery
                v.show(c.leaves, page, marks.filter { (it.anchor?.part ?: 0) == c.part })
            }
            slip?.takeIf { c != null }?.let { s ->
                val kept = marks.firstOrNull { it.id == s.id }
                SlipLayer(
                    view, model.epd, kept ?: s, onNote = { slip = it }, onTouched = model::touched,
                    onDetails = if (kept != null) ({ slip = null; note = s.id; over = Over.NOTE }) else null, onClose = { slip = null },
                )
            }
        }
        val close = { over = Over.NONE }
        when (over) {
            Over.NONE -> Unit
            Over.CONTENTS -> opened?.let { o -> TocSheet(o, chapter?.part ?: 0, chapter?.let { number(it, o) } ?: 1, close) { t -> close(); go(t) } }
            Over.LETTERS -> LettersSheet(model.prefs, close, model::change)
            Over.PAWN -> book?.let { b -> PawnSheet(model, b, chapter?.part ?: 0, close) }
            Over.NOTE -> marks.firstOrNull { it.id == note }?.let { a ->
                NoteSheet(model, a, view, close, onSlip = { close(); slip = a }) { e -> view.host?.edit(e); if (e is Edit.Drop) close() }
            }
            Over.FOOTNOTE -> Sheet("Note", close) {
                PaperText(footnote, PaperType.lead, lines = 18)
                PaperButton("Go there", icon = Icon.Next) { close(); scope.launch { opened?.follow(link)?.let(::jump) } }
            }
            Over.LINK -> Sheet("Link", close) {
                PaperText(link, lines = 6)
                PaperText("It opens in the device's browser, outside the vault.", PaperType.micro)
                PaperButton("Open in the browser", filled = true) {
                    close()
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }.onFailure { model.toast = "No browser on this device." }
                }
            }
        }
    }
}

private fun marker(a: Article, o: OpenBook, part: Int): Marker {
    val name = o.card.parts[part].title.ifBlank { "Part ${part + 1}" }
    return Marker(a, o.book.id, System::currentTimeMillis) { UUID.randomUUID().toString() }.apply { place = { it.copy(part = part, label = name) } }
}

/** The way through this book: what its chapters, marks and pages mean to the [Navigator]. */
@Composable
private fun Guide(
    o: OpenBook, c: Chapter, leaf: Int, n: Int, marks: List<Annotation>, elsewhere: Elsewhere?, modifier: Modifier,
    onPage: (Int) -> Unit, onToc: (BookToc) -> Unit, onPlace: (Place, Int?) -> Unit, onLeaf: (Int) -> Unit, onContents: () -> Unit, onClose: () -> Unit,
) {
    val pdf = o.card.format == Format.PDF
    val sheets = c.leaves as? PrintedLeaves
    val start = c.leaves.offset(leaf)
    val end = if (leaf + 1 < c.leaves.count) c.leaves.offset(leaf + 1) else END
    // An EPUB's chapters are its parts; those of a PDF start at pages.
    val at = if (pdf) o.stops.indexOfLast { it.page <= n } else o.stops.indexOfLast { it.toc.part <= c.part }
    val begun = at >= 0 && if (pdf) o.stops[at].page < n else o.stops[at].toc.part < c.part || leaf > 0
    val order = compareBy<Annotation>({ it.anchor?.part ?: 0 }, { it.anchor?.start ?: 0 }, { it.anchor?.pdfPage ?: 0 })
    val placed = remember(marks) { marks.filter { it.anchor != null }.sortedWith(order) }
    fun page(a: Annotation) = a.anchor!!.let { x -> x.pdfPage?.plus(1) ?: if (x.part == c.part) c.scale.page(x.start) else o.near(x.part ?: 0, x.start) }
    fun side(a: Annotation): Int = a.anchor!!.let { x ->
        val part = x.part ?: 0
        if (sheets != null && x.pdfPage != null) x.pdfPage!!.compareTo(n - 1) else if (part != c.part) part.compareTo(c.part) else if (x.start < start) -1 else if (x.start >= end) 1 else 0
    }
    fun open(a: Annotation): () -> Unit = { a.anchor!!.let { x -> onPlace(Place(x.part ?: 0, x.start), x.pdfPage) } }
    val from = if (pdf) o.stops.getOrNull(at)?.page ?: 1 else 0
    val to = if (pdf) (o.stops.getOrNull(at + 1)?.page ?: (o.pages + 1)) - 1 else 0
    val there = elsewhere?.let { o.pageOf(it.page, it.pages) }
    Navigator(
        n, o.pages, o.stops.getOrNull(at)?.toc?.title.orEmpty(), remember(o) { o.stops.map { Tick(it.page, it.toc.title, it.toc.level) } }, remember(placed, c) { placed.map(::page) },
        chapters = Steps(o.stops.getOrNull(if (begun) at else at - 1)?.let { { onToc(it.toc) } }, o.stops.getOrNull(at + 1)?.let { { onToc(it.toc) } }),
        marked = Steps(placed.lastOrNull { side(it) < 0 }?.let(::open), placed.firstOrNull { side(it) > 0 }?.let(::open)),
        inner = if (sheets != null || pdf) Inner(n - from, to - from + 1) { onPage(from + it) } else Inner(leaf, c.leaves.count, onLeaf),
        place = if (there != null && there != n) "BOOX: $there" to { onPage(there) } else null,
        onGo = onPage, onContents = onContents, onClose = onClose, modifier = modifier,
    )
}

@Composable
private fun TocSheet(o: OpenBook, part: Int, page: Int, onClose: () -> Unit, onGo: (BookToc) -> Unit) = Sheet("Contents", onClose) {
    val card = o.card
    PaperText(card.title.ifBlank { "Book" }, PaperType.name, lines = 2)
    PaperText(listOf(card.author, card.publisher, card.published).filter { it.isNotBlank() }.joinToString("  /  "), PaperType.micro, lines = 1)
    val rows = o.contents
    val here = (if (card.format == Format.PDF) rows.indexOfLast { it.page <= page } else rows.indexOfFirst { it.toc.part == part }.takeIf { it >= 0 } ?: rows.indexOfLast { it.toc.part < part }).coerceAtLeast(0)
    val per = 11
    var sheet by remember { mutableIntStateOf(here / per) }
    for ((i, r) in rows.withIndex().drop(sheet * per).take(per)) {
        val on = i == here
        val t = r.toc
        Row(Modifier.fillMaxWidth().then(if (on) Modifier.background(Paper.Ink) else Modifier).tap(t.title) { onGo(t) }.padding(horizontal = Space.xs, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            PaperText(t.title, if (t.level <= 1) PaperType.label else PaperType.body, Modifier.weight(1f).padding(start = Space.m * (t.level - 1).coerceIn(0, 4)), lines = 1, invert = on)
            // Sections inside a chapter of an EPUB: their page shows once one is there.
            if (i == 0 || rows[i - 1].toc.part != t.part || rows[i - 1].page != r.page) PaperText("${r.page}", PaperType.label, invert = on)
        }
    }
    val sheets = (rows.size + per - 1) / per
    if (sheets > 1) Turner(sheet, sheets) { sheet = (sheet + it).coerceIn(0, sheets - 1) }
}

/** What Pawn has of this book, the way into a chat about it, and the switch that keeps it here. */
@Composable
private fun PawnSheet(model: AppModel, b: Book, part: Int, onClose: () -> Unit) = Sheet("This book and Pawn", onClose) {
    PaperText(
        when {
            b.keptOut -> "Kept out of Pawn. Your marks stay on this device."
            b.linked && b.sent -> "Linked. Pawn has your marks and the book's text. The file stays here."
            b.linked -> "Linked. Your marks and the book's text go to Pawn, chapter by chapter, when this reader syncs. The file stays here."
            else -> "Pawn does not know this book. Your first mark, or a chat, links it: Pawn then gets your marks and the book's text, chapter by chapter. The file stays here."
        },
    )
    if (b.linked && model.pawnTooOld) PaperText("Pawn on the server is too old for books. They wait here until it is updated.", PaperType.micro)
    if (!b.keptOut) {
        val name = b.card.parts.getOrNull(part)?.title.orEmpty()
        PaperText("OPEN A CHAT IN PAWN'S PORTAL ABOUT", PaperType.micro)
        PaperButton("This chapter", Modifier.fillMaxWidth(), filled = true, icon = Icon.Chat) { onClose(); model.discuss(b.id, part = part) }
        if (name.isNotBlank()) PaperText(name, PaperType.micro, lines = 1)
        PaperButton("The whole book", Modifier.fillMaxWidth(), icon = Icon.Chat) { onClose(); model.discuss(b.id) }
    }
    Toggle("Keep out of Pawn", if (b.linked) "Nothing more is sent. What Pawn already has stays there until you delete it in the library." else "Marks and text of this book never leave this device.", b.keptOut) { model.keepOut(b.id, it) }
}
