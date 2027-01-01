package com.pawnai.reader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.pawnai.reader.AppModel
import com.pawnai.reader.Screen
import com.pawnai.reader.core.Item
import com.pawnai.reader.core.Progress
import com.pawnai.reader.core.Shelf
import com.pawnai.reader.core.Sort
import com.pawnai.reader.ui.paper.Choice
import com.pawnai.reader.ui.paper.CoverScene
import com.pawnai.reader.ui.paper.Field
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.IconButton
import com.pawnai.reader.ui.paper.Meter
import com.pawnai.reader.ui.paper.Nothing
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperBar
import com.pawnai.reader.ui.paper.PaperButton
import com.pawnai.reader.ui.paper.PaperIcon
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.Sheet
import com.pawnai.reader.ui.paper.SmallCut
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.Turner
import com.pawnai.reader.ui.paper.tap
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A title of two lines, the line under it, and two lines of summary. */
private val ROW = 118.dp

private val SORTS = listOf(Sort.NEWEST to "Newest first", Sort.LAST_READ to "Last read", Sort.READ_FIRST to "Read first", Sort.UNREAD_FIRST to "Unread first")

/** Where the list stands; kept while an article is open. */
class VaultState {
    var shelf by mutableStateOf(Shelf.UNREAD)
    var collection by mutableStateOf("")
    var query by mutableStateOf("")
    var page by mutableIntStateOf(0)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VaultScreen(model: AppModel, state: VaultState) {
    var items by remember { mutableStateOf<List<Item>?>(null) }
    var collections by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var searching by remember { mutableStateOf(state.query.isNotEmpty()) }
    var typed by remember { mutableStateOf(state.query) }
    var pairing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var removed by remember { mutableIntStateOf(0) }
    /** The article whose removal, or return, is being asked about. */
    var asked by remember { mutableStateOf<Item?>(null) }
    val sort = model.prefs.sort
    var pages by remember { mutableIntStateOf(1) }
    val turn = { by: Int -> state.page = (state.page + by).coerceIn(0, pages - 1) }
    DisposableEffect(Unit) { model.onTurn = turn; onDispose { model.onTurn = null } }

    LaunchedEffect(model.revision, state.shelf, state.collection, state.query, sort) {
        val q = state.query
        val here = model.read { o -> collections = o.store.collections(); removed = o.store.removedCount(); if (q.isBlank()) o.store.items(state.shelf, state.collection, sort) else o.store.search(q) } ?: return@LaunchedEffect
        items = here
        // Pawn searches more than this device holds; its finds go below ours.
        if (q.isNotBlank() && model.online && model.paired) {
            val ids = withContext(Dispatchers.IO) { runCatching { model.api()?.search(q) }.getOrNull() }.orEmpty()
            model.read { o -> o.store.byIds(ids.filter { id -> here.none { it.id == id } }) }?.let { items = here + it }
        }
    }

    Box(Modifier.fillMaxSize().background(Paper.Sheet)) {
        Column {
            PaperBar("Vault") {
                IconButton(Icon.Search, "Search", invert = true, on = searching) { searching = !searching; if (!searching) { typed = ""; state.query = ""; state.page = 0 } }
                IconButton(Icon.Marks, "All marks", invert = true) { model.go(Screen.Marks) }
                IconButton(Icon.Sync, "Sync now", invert = true, on = model.progress != null, enabled = model.paired) { model.sync() }
                IconButton(Icon.Settings, "Settings", invert = true) { model.go(Screen.Settings) }
                IconButton(Icon.Lock, "Lock", invert = true) { model.lock() }
            }
            SyncLine(model) { pairing = true }
            Tabs(model)
            if (searching) Field(typed, { typed = it }, "Search titles, texts and your notes", Modifier.padding(horizontal = Space.l, vertical = Space.s), action = ImeAction.Search) { state.query = typed; state.page = 0 }
            else FlowRow(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                val shelves = listOf(Shelf.UNREAD to "Unread", Shelf.DEVICE to "On device", Shelf.ANNOTATED to "Marked", Shelf.READ to "Read", Shelf.ALL to "All")
                Choice(if (removed > 0 || state.shelf == Shelf.REMOVED) shelves + (Shelf.REMOVED to "Removed") else shelves, state.shelf) { state.shelf = it; state.page = 0 }
                Choice(listOf(true to if (sort == Sort.NEWEST) "Sort" else SORTS.first { it.first == sort }.second), sort != Sort.NEWEST) { sorting = true }
                if (collections.isNotEmpty() || state.collection.isNotEmpty()) Choice(listOf(true to state.collection.ifEmpty { "Collection" }), state.collection.isNotEmpty()) { choosing = true }
            }
            val list = items
            when {
                list == null -> Box(Modifier.weight(1f))
                list.isEmpty() -> Nothing(
                    if (state.query.isNotEmpty()) "No match" else "Empty shelf",
                    when {
                        state.query.isNotEmpty() -> "Nothing holds all of these words."
                        !model.paired -> "Pair this reader with Pawn, and your library comes here."
                        state.shelf == Shelf.UNREAD -> "Everything is read. Save something in Pawn's library and sync."
                        state.shelf == Shelf.ANNOTATED -> "Underline a line or write in a margin, and the article shows up here."
                        state.shelf == Shelf.REMOVED -> "What you take off this reader waits here, in case you want it back."
                        else -> "Nothing on this shelf yet."
                    },
                    Modifier.weight(1f),
                )
                else -> BoxWithConstraints(Modifier.weight(1f)) {
                    val per = (maxHeight / ROW).toInt().coerceAtLeast(1)
                    LaunchedEffect(list.size, per) { pages = (list.size + per - 1) / per; state.page = state.page.coerceIn(0, pages - 1) }
                    Column { list.drop(state.page * per).take(per).forEach { ItemRow(it, onAsk = { asked = it }, onKeep = { model.keepHere(it, !it.onDevice) }) { if (it.removed) asked = it else model.go(Screen.Reader(it.id)) } } }
                }
            }
            if (!list.isNullOrEmpty()) Turner(state.page, pages, middle = "${state.page + 1} / $pages   ${list.size} ARTICLES", onTurn = turn)
        }
        if (pairing) PairSheet(model) { pairing = false }
        asked?.let { RemoveSheet(model, it) { asked = null } }
        if (sorting) Sheet("Sort", { sorting = false }) {
            for ((by, name) in SORTS) PaperButton(name, Modifier.fillMaxWidth(), filled = by == sort) { model.change(model.prefs.copy(sort = by)); state.page = 0; sorting = false }
        }
        if (choosing) Sheet("Collection", { choosing = false }) {
            PaperButton("All", Modifier.fillMaxWidth(), filled = state.collection.isEmpty()) { state.collection = ""; state.page = 0; choosing = false }
            for ((name, n) in collections.take(10)) PaperButton("$name  $n", Modifier.fillMaxWidth(), filled = state.collection == name) { state.collection = name; state.page = 0; choosing = false }
        }
    }
}

/** Removing is of this reader only, and can be taken back: the sheet says both. */
@Composable
private fun RemoveSheet(model: AppModel, item: Item, onClose: () -> Unit) = Sheet(if (item.removed) "Removed" else "Remove", onClose) {
    PaperText(item.title, PaperType.name, lines = 3)
    if (item.removed) {
        PaperText("You took this article off this reader. It is still in Pawn, and so are your marks.")
        PaperButton("Bring it back", filled = true, icon = Icon.Undo) { onClose(); model.restore(item) }
    } else {
        PaperText("Its text, pictures and narration leave this reader, and syncing does not bring them back.")
        PaperText("The article and your marks stay in Pawn. The shelf Removed brings it back here.", PaperType.micro)
        PaperButton("Remove from this reader", filled = true, icon = Icon.Trash) { onClose(); model.remove(item) }
    }
}

@Composable
internal fun SyncLine(model: AppModel, onPair: () -> Unit) {
    val p = model.progress
    val r = model.lastReport
    val text = when {
        !model.paired -> if (model.server.isEmpty()) "Not paired with Pawn" else "Not paired any more"
        p != null -> when (p.step) {
            Progress.Step.SENDING -> "Sending your notes"
            Progress.Step.LISTING -> "Checking the list"
            Progress.Step.BOOKS -> "Sending a book's text ${p.done} / ${p.total}"
            Progress.Step.READING -> "Saving articles ${p.done} / ${p.total}"
            Progress.Step.AUDIO -> "Saving narrations ${p.done} / ${p.total}"
        }
        model.syncError.isNotEmpty() -> model.syncError
        r?.full == true -> "The space you allowed is full: older articles stay in Pawn"
        r?.emptyServer == true -> "Pawn lists no articles, so nothing was changed here"
        model.lastSync.isNotEmpty() -> (if (model.online) "" else "Offline. ") + "Synced ${ago(model.lastSync)}"
        else -> "Not synced yet"
    }
    Row(
        Modifier.fillMaxWidth().height(40.dp).drawBehind { drawLine(Paper.Mist, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }.padding(horizontal = Space.l),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        PaperText(text, PaperType.micro, Modifier.weight(1f), lines = 1)
        if (p != null && p.total > 0) Meter(p.done.toFloat() / p.total, Modifier.width(160.dp))
        if (!model.paired) Box(Modifier.height(40.dp).tap("Pair", onTap = onPair).padding(vertical = 5.dp).background(Paper.Ink, SmallCut).padding(horizontal = Space.m), contentAlignment = Alignment.Center) { PaperText("PAIR", PaperType.label, invert = true) }
    }
}

fun ago(at: String): String {
    val d = runCatching { Duration.between(Instant.parse(at), Instant.now()) }.getOrNull() ?: return "earlier"
    return when {
        d.toMinutes() < 2 -> "just now"
        d.toHours() < 1 -> "${d.toMinutes()} minutes ago"
        d.toHours() < 48 -> "${d.toHours()} hours ago"
        else -> "${d.toDays()} days ago"
    }
}

@Composable
private fun ItemRow(it: Item, onAsk: () -> Unit, onKeep: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(ROW).tap(it.title, onTap = onOpen).drawBehind { drawLine(Paper.Mist, Offset(16.dp.toPx(), size.height), Offset(size.width - 16.dp.toPx(), size.height), 1.dp.toPx()) }
            .padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(76.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            CoverScene(it.url, Modifier.fillMaxWidth().weight(1f))
            if (it.progress > 0.01f) Meter(it.progress)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            PaperText(it.title, PaperType.name, lines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                // Whoever wrote it comes last: that is what a narrow line may cut.
                val about = listOf(it.site, if (it.minutes > 0) "${it.minutes} min" else "", it.published, it.author.take(40))
                PaperText(about.filter { s -> s.isNotBlank() }.joinToString(" / "), PaperType.micro, Modifier.weight(1f), lines = 1)
                if (it.hasAudio) PaperIcon(Icon.Speaker, size = 15.dp, color = if (it.audioHere) Paper.Ink else Paper.Mist)
                if (it.marks > 0) { PaperIcon(Icon.Pen, size = 15.dp); PaperText("${it.marks}", PaperType.micro) }
            }
            if (it.why.isNotBlank() || it.summary.isNotBlank()) PaperText(it.why.ifBlank { it.summary }, PaperType.micro, lines = 2)
        }
        Row {
            if (!it.removed) Kept(it, onKeep)
            IconButton(if (it.removed) Icon.Undo else Icon.Trash, if (it.removed) "Bring back" else "Remove from this reader", onTap = onAsk)
        }
    }
}

/** Filled: here. Hollow: only in Pawn. A tap changes that. */
@Composable
private fun Kept(it: Item, onTap: () -> Unit) {
    val what = if (it.onDevice) "On this device: take it off" else "Only in Pawn: fetch it"
    Box(Modifier.size(Space.touch).semantics { contentDescription = what }.tap(what, onTap = onTap), contentAlignment = Alignment.Center) {
        Box(Modifier.size(26.dp).background(if (it.onDevice) Paper.Ink else Paper.Sheet, SmallCut).border(1.6.dp, Paper.Ink, SmallCut), contentAlignment = Alignment.Center) {
            PaperIcon(if (it.onDevice) Icon.Check else Icon.Down, size = 17.dp, color = if (it.onDevice) Paper.Sheet else Paper.Ink)
        }
    }
}
