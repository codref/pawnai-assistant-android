package com.pawnai.reader.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.sdk.strings
import com.pawnai.reader.AppModel
import com.pawnai.reader.Prefs
import com.pawnai.reader.Screen
import com.pawnai.reader.core.Anchoring
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.Edit
import com.pawnai.reader.core.Item
import com.pawnai.reader.core.Marker
import com.pawnai.reader.core.Paginator
import com.pawnai.reader.core.Sync
import com.pawnai.reader.page.Geometry
import com.pawnai.reader.page.Laid
import com.pawnai.reader.page.PageView
import com.pawnai.reader.page.Typesetter
import com.pawnai.reader.ui.paper.Choice
import com.pawnai.reader.ui.paper.Field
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
import com.pawnai.reader.ui.paper.Turner
import com.pawnai.reader.ui.paper.tap
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Panel { NONE, CONTENTS, LETTERS, LISTEN, NOTE, LINK, TALK }

@Composable
fun ReaderScreen(model: AppModel, at: Screen.Reader) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    var item by remember(at.id) { mutableStateOf<Item?>(null) }
    var article by remember(at.id) { mutableStateOf<Article?>(null) }
    var lang by remember(at.id) { mutableStateOf("") }
    var error by remember(at.id) { mutableStateOf("") }
    var laid by remember(at.id) { mutableStateOf<Laid?>(null) }
    var page by remember(at.id) { mutableIntStateOf(0) }
    /** The place in the article: it stays when the text size changes. */
    var place by remember(at.id) { mutableIntStateOf(-1) }
    var marks by remember(at.id) { mutableStateOf<List<Annotation>>(emptyList()) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    /** The way through the article is open, since page [before]. */
    var guide by remember(at.id) { mutableStateOf(false) }
    var before by remember(at.id) { mutableIntStateOf(0) }
    var note by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    /** The open post-it: a kept note, or one that is new until something is written. */
    var slip by remember(at.id) { mutableStateOf<Annotation?>(null) }
    var picking by remember { mutableStateOf(false) }
    var writeOnly by remember { mutableStateOf(false) }
    var erasing by remember { mutableStateOf(false) }
    /** Only the page and a thin line: kept for each article. [shown]: the controls lie over that page for a moment. */
    var reduced by remember(at.id) { mutableStateOf(false) }
    var shown by remember(at.id) { mutableStateOf(false) }
    var ghosts by remember { mutableStateOf(false) }
    val files = remember(at.id) { mutableMapOf<String, String>() }
    val view = remember(at.id) { PageView(context, model.epd, model.fonts) }

    LaunchedEffect(at.id, model.revision) {
        val it = model.read { o -> o.store.item(at.id) } ?: return@LaunchedEffect
        item = it
        marks = model.annotations(at.id)
        if (article != null) return@LaunchedEffect
        // Before the first page is set, or it would be set twice.
        reduced = model.reduced(at.id)
        if (!it.onDevice) { error = ""; model.fetch(it)?.let { e -> error = e; return@LaunchedEffect } }
        val text = model.read { o -> files.putAll(o.store.files(at.id)); o.store.article(at.id) } ?: return@LaunchedEffect
        val parsed = withContext(Dispatchers.Default) { Article.parse(text.markdown) }
        if (place < 0) {
            val mark = marks.firstOrNull { a -> a.id == at.annotation }?.anchor?.let { a -> Anchoring.locate(parsed.text, a) }
            place = mark?.start ?: it.readPos
        }
        view.marker = Marker(parsed, at.id, System::currentTimeMillis) { UUID.randomUUID().toString() }
        view.picture = { src -> files[src]?.let { f -> model.picture(at.id, f) } }
        article = parsed
    }

    fun turn(by: Int) {
        val l = laid ?: return
        val next = (page + by).coerceIn(0, l.pages.size - 1)
        // Past the end: there is nothing more to read, so what else can be done comes up.
        if (next == page) { if (by > 0) shown = true; return }
        if (!guide) shown = false
        page = next
        slip = null
        place = l.offset(next)
        val total = l.article.text.length
        val offset = if (next == l.pages.size - 1) total else place
        model.write(refresh = false) { it.store.setReadPos(at.id, offset, total) }
    }

    DisposableEffect(at.id) {
        model.onTurn = ::turn
        view.host = object : PageView.Host {
            override fun turn(by: Int) = turn(by)
            override fun edit(e: Edit) {
                model.edit(e)
                marks = if (e is Edit.Put) marks.filter { it.id != e.annotation.id } + e.annotation else marks.filter { it.id != (e as Edit.Drop).id }
            }
            override fun open(annotation: String) { note = annotation; panel = Panel.NOTE }
            override fun slip(note: Annotation) { slip = note; picking = false; erasing = false }
            override fun link(href: String) { link = href; panel = Panel.LINK }
            override fun middle() { if (guide) { guide = false; shown = false } else if (reduced) shown = !shown }
            override fun touched() = model.touched()
        }
        onDispose { model.onTurn = null; view.host = null; model.syncSoon(1_500) }
    }

    fun guide(on: Boolean) { slip = null; guide = on; shown = on; before = page }
    fun reduce(on: Boolean) { guide(false); reduced = on; ghosts = true; model.reduce(at.id, on) }
    // Whatever comes up over the page takes the place of the controls.
    LaunchedEffect(panel, slip) { if (panel != Panel.NONE || slip != null) shown = false }
    LaunchedEffect(laid) { if (ghosts) { delay(200); ghosts = false; model.epd.clean(view) } }
    BackHandler(reduced && shown) { shown = false }
    BackHandler(guide) { guide(false) }
    BackHandler(panel != Panel.NONE) { panel = Panel.NONE }

    Box(Modifier.fillMaxSize().background(Paper.Sheet)) {
        ReadingFrame(
            reduced, shown,
            bar = {
                PaperBar(item?.site?.ifBlank { null } ?: "Article", onBack = { model.go(Screen.Vault) }) {
                    IconButton(Icon.Pen, "Handwriting only", invert = true, on = writeOnly) { shown = false; writeOnly = !writeOnly; erasing = false; picking = false }
                    IconButton(Icon.Eraser, "Eraser", invert = true, on = erasing) { shown = false; erasing = !erasing; writeOnly = false; picking = false }
                    IconButton(Icon.Slip, "Post-it: then touch a line", invert = true, on = picking) { shown = false; picking = !picking; erasing = false; writeOnly = false }
                    IconButton(Icon.Undo, "Undo the last mark", invert = true) { slip = null; view.undo() }
                    IconButton(Icon.Chat, "Discuss in Pawn", invert = true) { panel = Panel.TALK }
                    IconButton(Icon.Speaker, "Listen", invert = true, on = model.narrator.item == at.id && model.narrator.playing) { panel = Panel.LISTEN }
                    IconButton(Icon.Letters, "Text and page", invert = true) { panel = Panel.LETTERS }
                    IconButton(Icon.Contents, "Contents", invert = true) { panel = Panel.CONTENTS }
                    IconButton(if (reduced) Icon.Full else Icon.Reduce, if (reduced) "Full view" else "Reduce the view", invert = true) { reduce(!reduced) }
                }
            },
            foot = {
                laid?.let { l ->
                    val last = page == l.pages.size - 1
                    if (last && item?.status == "unread") Row(Modifier.fillMaxWidth().padding(Space.s), horizontalArrangement = Arrangement.Center) {
                        PaperButton("Done: mark as read", filled = true, icon = Icon.Check) { model.write { it.store.setStatus(at.id, "read") }; model.syncSoon(3_000); model.go(Screen.Vault) }
                    }
                    Meter((page + 1f) / l.pages.size, Modifier.height(5.dp))
                    val title = item?.title.orEmpty()
                    Turner(
                        page, l.pages.size, middle = "PAGE ${page + 1} / ${l.pages.size}    ${percent(page + 1, l.pages.size)}", under = title.uppercase(),
                        open = guide, onMiddle = { guide(!guide) }, onTurn = ::turn,
                    )
                }
            },
            line = {
                laid?.let { l -> ThinLine(page + 1, l.pages.size, listOfNotNull(toolSign(writeOnly, erasing, picking) { writeOnly = false; erasing = false; picking = false })) { guide(true) } }
            },
            navigator = if (!guide) null else ({
                laid?.let { l ->
                    val ticks = remember(l) { l.article.toc.map { t -> Tick(l.pages.indexOfFirst { p -> p.rows.any { it.row.block == t.block } }.coerceAtLeast(0) + 1, t.title, t.level - 1) } }
                    val at = remember(l, marks) { marks.mapNotNull { a -> a.anchor?.let { Anchoring.locate(l.article.text, it) }?.let { l.pageOf(it.start) + 1 } }.sorted() }
                    fun to(p: Int?): (() -> Unit)? = p?.let { { turn(it - 1 - page) } }
                    Navigator(
                        page + 1, l.pages.size, ticks.lastOrNull { it.page <= page + 1 }?.title.orEmpty(), ticks, at,
                        chapters = Steps(to(ticks.lastOrNull { it.page <= page }?.page), to(ticks.firstOrNull { it.page > page + 1 }?.page)),
                        marked = Steps(to(at.lastOrNull { it <= page }), to(at.firstOrNull { it > page + 1 })), inner = null,
                        place = if (before != page) "Back to ${before + 1}" to { turn(before - page) } else null,
                        onGo = { turn(it - 1 - page) }, onContents = { guide(false); panel = Panel.CONTENTS }, onClose = { guide(false) },
                    )
                }
            }),
        ) {
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val style = model.prefs.style
            LaunchedEffect(article, style, w, h) {
                val a = article ?: return@LaunchedEffect
                val l = withContext(Dispatchers.Default) {
                    Typesetter(model.fonts).lay(a, Geometry(w, h, density, style), style, item?.let { lang }.orEmpty()) { src ->
                        files[src]?.let { f -> model.picture(at.id, f) }?.let { b -> b.width to b.height }
                    }
                }
                laid = l
                page = if (place >= a.text.length) l.pages.size - 1 else Paginator.pageOf(l.pages, a, place)
            }
            if (error.isNotEmpty()) Nothing("Not on this device", error)
            else if (laid == null) Nothing(if (article == null) "Fetching" else "Setting the page", item?.title.orEmpty())
            else AndroidView({ view }, Modifier.fillMaxSize()) { v ->
                v.writeOnly = writeOnly
                v.erasing = erasing
                v.picking = picking
                v.marker?.wide = model.prefs.wideNotes
                v.cleanEvery = model.prefs.cleanEvery
                laid?.let { v.show(it, page, marks) }
            }
            slip?.takeIf { laid != null }?.let { s ->
                val kept = marks.firstOrNull { it.id == s.id }
                SlipLayer(
                    view, model.epd, kept ?: s, onNote = { slip = it }, onTouched = model::touched,
                    onDetails = if (kept != null) ({ slip = null; note = s.id; panel = Panel.NOTE }) else null, onClose = { slip = null },
                )
            }
        }
        val close = { panel = Panel.NONE }
        when (panel) {
            Panel.NONE -> Unit
            Panel.CONTENTS -> ContentsSheet(laid, page, item, close) { p -> close(); turn(p - page) }
            Panel.LETTERS -> LettersSheet(model.prefs, close, model::change)
            Panel.TALK -> Sheet("Discuss", close) {
                PaperText("Opens a chat about this article in Pawn's portal, where you can go on at a keyboard.")
                PaperButton("Discuss this article", filled = true, icon = Icon.Chat) { close(); model.discuss(at.id) }
            }
            Panel.LISTEN -> item?.let { ListenSheet(model, it, close) }
            Panel.NOTE -> marks.firstOrNull { it.id == note }?.let { a ->
                NoteSheet(model, a, view, close, onSlip = { close(); slip = a }) { e -> view.host?.edit(e); if (e is Edit.Drop) close() }
            }
            Panel.LINK -> Sheet("Link", close) {
                PaperText(link)
                PaperText("It opens in the device's browser, outside the vault.", PaperType.micro)
                PaperButton("Open in the browser", filled = true) {
                    close()
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }.onFailure { model.toast = "No browser on this device." }
                }
            }
        }
    }
}

@Composable
private fun ContentsSheet(l: Laid?, page: Int, item: Item?, onClose: () -> Unit, onGo: (Int) -> Unit) = Sheet("Contents", onClose) {
    if (item != null) {
        PaperText(item.title, PaperType.name, lines = 3)
        PaperText(listOf(item.author, item.published, if (item.minutes > 0) "${item.minutes} min" else "").filter { it.isNotBlank() }.joinToString("  /  "), PaperType.micro)
        if (item.summary.isNotBlank()) PaperText(item.summary, PaperType.body, lines = 6)
    }
    if (l == null) return@Sheet
    var from by remember { mutableIntStateOf(0) }
    val per = 9
    val rows = l.article.toc.map { t -> t to l.pages.indexOfFirst { p -> p.rows.any { it.row.block == t.block } } }
    for ((t, p) in rows.drop(from).take(per)) Row(Modifier.fillMaxWidth().tap(t.title) { onGo(p) }.padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
        PaperText(t.title, if (t.level <= 2) PaperType.label else PaperType.body, Modifier.weight(1f).padding(start = Space.m * (t.level - 1).coerceIn(0, 3)), lines = 1)
        PaperText("${p + 1}", PaperType.label)
    }
    if (rows.isEmpty()) PaperText("This article has no headings.", PaperType.micro)
    if (rows.size > per) Turner(from / per, (rows.size + per - 1) / per) { from = (from + it * per).coerceIn(0, rows.size - 1) }
}

@Composable
internal fun LettersSheet(p: Prefs, onClose: () -> Unit, onChange: (Prefs) -> Unit) = Sheet("Text and page", onClose) {
    PaperText("SIZE", PaperType.micro)
    Choice(listOf(15f, 16.5f, 18f, 20f, 23f, 27f).mapIndexed { i, s -> s to "${i + 1}" }, p.style.size) { onChange(p.copy(style = p.style.copy(size = it))) }
    PaperText("FACE", PaperType.micro)
    Choice(listOf(false to "Book", true to "Terminal"), p.style.mono) { onChange(p.copy(style = p.style.copy(mono = it))) }
    PaperText("WRITING MARGIN", PaperType.micro)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        Choice(listOf(false to "Left", true to "Right"), p.style.marginRight) { onChange(p.copy(style = p.style.copy(marginRight = it))) }
        Choice(listOf(120f to "Narrow", 190f to "Normal", 260f to "Wide"), p.style.margin) { onChange(p.copy(style = p.style.copy(margin = it))) }
    }
    PaperText("A MARGIN NOTE BELONGS TO", PaperType.micro)
    Choice(listOf(true to "Lines beside it", false to "Its first line"), p.wideNotes) { onChange(p.copy(wideNotes = it)) }
    PaperText("CLEAN THE PANEL EVERY", PaperType.micro)
    Choice(listOf(1 to "1", 3 to "3", 6 to "6", 12 to "12 pages"), p.cleanEvery) { onChange(p.copy(cleanEvery = it)) }
}

/** One mark: its passage, what Pawn read in the handwriting, the answer to a "?", and where it can go. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoteSheet(model: AppModel, a: Annotation, view: PageView, onClose: () -> Unit, onSlip: () -> Unit, onEdit: (Edit) -> Unit) = Sheet(if (a.noteOnly) "Note" else "Highlight", onClose) {
    var text by remember(a.id) { mutableStateOf(a.body) }
    var boards by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val scope = rememberCoroutineScope()
    a.anchor?.exact?.ifBlank { null }?.let { PaperText("“$it”", PaperType.lead, lines = 5) }
    // Only where the note starts on this page: elsewhere its lines are out of sight.
    view.lines(a)?.let { lines ->
        if (a.noteOnly) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PaperText("BELONGS TO ${linesText(lines.first)}", PaperType.micro, Modifier.weight(1f))
            LineStepper(lines) { view.cover(a, it) }
            if (a.ink != null && !a.slip) PaperButton("Beside it") { view.cover(a, 0) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PaperButton(if (a.ink == null) "Post-it" else "Write more", icon = Icon.Slip, onTap = onSlip)
            view.above(a)?.let { up -> PaperButton("Join to the one above", icon = Icon.Join) { view.join(up, a); onClose() } }
        }
    }
    if (a.ink != null) PaperText(
        when (a.inkState) {
            "done" -> "Pawn read this in your handwriting. Correct it if it is wrong: your version stays."
            "unclear", "failed" -> "Pawn could not read this. Write what it says, so it can be found and used."
            else -> "Pawn reads your handwriting after the next sync."
        }, PaperType.micro,
    )
    Field(text, { text = it }, "Note. Start with ? to ask Pawn", lines = 3)
    if (a.answer.isNotBlank()) Column(Modifier.fillMaxWidth().background(Paper.Ink).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        PaperText("PAWN", PaperType.label, invert = true)
        PaperText(a.answer.replace(Regex("[*_`]{1,3}"), ""), PaperType.lead, lines = 14, invert = true)
    } else when (a.answerState) {
        "queued", "working" -> PaperText("Pawn is working on your question.", PaperType.micro)
        "failed" -> PaperText("Pawn could not answer. Change the question to ask again.", PaperType.micro)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        PaperButton("Save", filled = true, enabled = text != a.body) { onEdit(Edit.Put(a.copy(body = text.trim(), inkState = if (a.ink != null && text.isNotBlank()) "done" else a.inkState))); model.syncSoon(1_000); onClose() }
        PaperButton("Board", icon = Icon.Board, enabled = a.rev.isNotEmpty() && model.online) {
            scope.launch { boards = withContext(Dispatchers.IO) { runCatching { model.api()?.boards() }.getOrNull() }.orEmpty() }
        }
        PaperButton("Discuss", icon = Icon.Chat) { model.discuss(a.itemId, a.id); onClose() }
        PaperButton("Delete", icon = Icon.Trash) { onEdit(Edit.Drop(a.id)) }
    }
    boards?.let { list ->
        PaperText(if (list.isEmpty()) "No boards to send it to." else "Send to:", PaperType.micro)
        for ((name, title) in list.take(6)) PaperButton(title, Modifier.fillMaxWidth()) { model.ask("Sent to $title") { it.sendToBoard(name, a.id) }; onClose() }
    }
}

@Composable
private fun ListenSheet(model: AppModel, item: Item, onClose: () -> Unit) = Sheet("Listen", onClose) {
    val n = model.narrator
    var langs by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var voices by remember { mutableStateOf<List<Triple<String, String, List<String>>>>(emptyList()) }
    var asking by remember { mutableStateOf(false) }
    var wanted by remember { mutableStateOf(false) }
    LaunchedEffect(model.revision) { wanted = model.read { it.store.meta(Sync.wantAudio(item.id)) } == "1" }
    // While Pawn is making it, look again now and then.
    LaunchedEffect(wanted, item.audioHere) { while (wanted && !item.audioHere) { delay(20_000); model.sync() } }
    if (item.audioHere) {
        val mine = n.item == item.id
        val at = if (mine) n.position else item.playPosition.toFloat()
        val length = if (mine) n.length else item.audioSeconds.toFloat()
        PaperText(item.title, PaperType.name, lines = 2)
        Meter(if (length > 0) at / length else 0f)
        PaperText("${clock(at)}  /  ${clock(length)}", PaperType.label)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PaperButton("- 15 s", enabled = mine) { n.skip(-15) }
            PaperButton(if (mine && n.playing) "Pause" else "Play", filled = true, icon = if (mine && n.playing) Icon.Pause else Icon.Play) { if (mine) n.toggle() else n.play(item) }
            PaperButton("+ 15 s", enabled = mine) { n.skip(15) }
        }
        Choice(listOf(0.8f, 1f, 1.2f, 1.5f, 1.8f).map { it to "$it ×" }, model.prefs.speed) { n.speed(it) }
    } else if (item.hasAudio) {
        PaperText("Pawn has a narration of this article, ${clock(item.audioSeconds.toFloat())} long.")
        PaperButton(if (wanted) "Saving it" else "Save it on this device", filled = true, icon = Icon.Down, enabled = !wanted && model.online) { wanted = true; model.write { it.store.setMeta(Sync.wantAudio(item.id), "1") }; model.sync() }
    } else if (item.narrating || wanted) {
        PaperText(if (item.narration.isBlank()) "Pawn is making the narration. It comes here by itself." else "Pawn is making the narration: ${item.narration}.")
    } else {
        PaperText("Pawn tells this article in its own words, in a few minutes of audio, and it is stored here for offline listening.")
        if (item.narration.startsWith("failed")) PaperText("Last time it failed. ${item.narration}", PaperType.micro)
    }
    if (item.narrating || (wanted && !item.hasAudio)) return@Sheet
    if (!asking) PaperButton(if (item.hasAudio) "Make a new one" else "Ask Pawn for a narration", filled = !item.hasAudio, enabled = model.online && model.paired) { asking = true }
    else {
        LaunchedEffect(Unit) {
            val o = withContext(Dispatchers.IO) { runCatching { model.api()?.voices() }.getOrNull() } ?: return@LaunchedEffect
            langs = o.list("languages").map { it.str("code").orEmpty() to it.str("name").orEmpty() }
            voices = o.list("voices").map { Triple(it.str("id").orEmpty(), it.str("name").orEmpty(), it.strings("languages")) }
        }
        val p = model.prefs
        PaperText("LANGUAGE", PaperType.micro)
        Options(listOf("" to "As the article") + langs, p.lang) { model.change(p.copy(lang = it, voice = "")) }
        val fit = voices.filter { p.lang.isNotEmpty() && p.lang in it.third }
        if (fit.isNotEmpty()) { PaperText("VOICE", PaperType.micro); Options(listOf("" to "Pawn's choice") + fit.map { it.first to it.second }, p.voice) { model.change(p.copy(voice = it)) } }
        PaperButton("Ask", filled = true) {
            wanted = true
            model.write { it.store.setMeta(Sync.wantAudio(item.id), "1") }
            model.ask("Pawn is making the narration") { it.narrate(item.id, p.lang, p.voice) }
            onClose()
        }
    }
}

/** Choices that may not fit one line. */
@Composable
private fun Options(all: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) { all.take(16).chunked(4).forEach { row -> Choice(row.map { (v, t) -> v to t.take(14) }, value, onPick = onPick) } }
}

fun clock(seconds: Float): String = seconds.toInt().coerceAtLeast(0).let { "%d:%02d".format(it / 60, it % 60) }
