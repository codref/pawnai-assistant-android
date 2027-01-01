package com.pawnai.reader.ui

import android.Manifest
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.pawnai.reader.AppModel
import com.pawnai.reader.Screen
import com.pawnai.reader.core.DeviceShelf
import com.pawnai.reader.core.Sort
import com.pawnai.reader.core.Volume
import com.pawnai.reader.library.Shelves
import com.pawnai.reader.ui.paper.BookCover
import com.pawnai.reader.ui.paper.Choice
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
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.Turner
import com.pawnai.reader.ui.paper.brackets
import com.pawnai.reader.ui.paper.tap
import kotlin.math.roundToInt

private val VOLUME = 104.dp
private const val FOLDERS = 9
/** Where Android keeps the device's own files; a memory card is beside it. */
private const val DEVICE = "/storage/emulated/0"
private val ORDERS = listOf(Sort.NEWEST to "Newest first", Sort.LAST_READ to "Last read", Sort.READ_FIRST to "Read first", Sort.UNREAD_FIRST to "Unread first")

/** Where the shelf of files stands; kept while a book is open. */
class DeviceState {
    var shelf by mutableStateOf(DeviceShelf.ALL)
    var folder by mutableStateOf("")
    var query by mutableStateOf("")
    var page by mutableIntStateOf(0)
}

/** The EPUB and PDF files of this device. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceScreen(model: AppModel, state: DeviceState) {
    var books by remember { mutableStateOf<List<Volume>?>(null) }
    var folders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var covers by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var searching by remember { mutableStateOf(state.query.isNotEmpty()) }
    var typed by remember { mutableStateOf(state.query) }
    var pairing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var pages by remember { mutableIntStateOf(1) }
    val sort = model.prefs.sort
    val turn = { by: Int -> state.page = (state.page + by).coerceIn(0, pages - 1) }
    DisposableEffect(Unit) { model.onTurn = turn; onDispose { model.onTurn = null } }
    LaunchedEffect(Unit) { model.lookForBooks() }
    LaunchedEffect(model.revision, state.shelf, state.folder, state.query, sort) {
        val q = state.query
        books = model.read { o -> folders = o.store.books.folders(); if (q.isBlank()) o.store.books.volumes(state.shelf, state.folder, sort) else o.store.books.search(q) } ?: return@LaunchedEffect
    }

    Box(Modifier.fillMaxSize().background(Paper.Sheet)) {
        Column {
            PaperBar("Device") {
                IconButton(Icon.Search, "Search", invert = true, on = searching) { searching = !searching; if (!searching) { typed = ""; state.query = ""; state.page = 0 } }
                IconButton(Icon.Folder, "Folder", invert = true, on = state.folder.isNotEmpty(), enabled = folders.isNotEmpty()) { choosing = true }
                IconButton(Icon.Sync, "Look for files again", invert = true, on = model.scanning, enabled = model.filesAllowed) { model.lookForBooks(now = true) }
                IconButton(Icon.Marks, "All marks", invert = true) { model.go(Screen.Marks) }
                IconButton(Icon.Settings, "Settings", invert = true) { model.go(Screen.Settings) }
                IconButton(Icon.Lock, "Lock", invert = true) { model.lock() }
            }
            SyncLine(model) { pairing = true }
            Tabs(model)
            if (!model.filesAllowed) { Permission(model, Modifier.weight(1f)); return@Column }
            if (searching) Field(typed, { typed = it }, "Search titles, authors, file names and your notes", Modifier.padding(horizontal = Space.l, vertical = Space.s), action = ImeAction.Search) { state.query = typed; state.page = 0 }
            else FlowRow(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Choice(listOf(DeviceShelf.ALL to "All", DeviceShelf.RECENT to "Recent", DeviceShelf.MARKED to "Marked", DeviceShelf.EPUB to "EPUB", DeviceShelf.PDF to "PDF"), state.shelf) { state.shelf = it; state.page = 0 }
                Choice(listOf(true to if (sort == Sort.NEWEST) "Sort" else ORDERS.first { it.first == sort }.second), sort != Sort.NEWEST) { sorting = true }
                if (state.folder.isNotEmpty()) Choice(listOf(true to state.folder.substringAfterLast('/')), true) { choosing = true }
            }
            val list = books
            when {
                list == null -> Box(Modifier.weight(1f))
                list.isEmpty() && model.scanning -> Nothing("Looking around", "Going through this device's folders for EPUB and PDF files.", Modifier.weight(1f))
                list.isEmpty() -> Nothing(
                    if (state.query.isNotEmpty()) "No match" else "Empty shelf",
                    when {
                        state.query.isNotEmpty() -> "Nothing here holds all of these words."
                        state.shelf == DeviceShelf.MARKED -> "Mark a line in a book, and the book shows up here and in Pawn."
                        state.shelf == DeviceShelf.RECENT -> "Books you open, and files that are new, show up here."
                        else -> "Put EPUB or PDF files on this device, in any folder, and look again."
                    },
                    Modifier.weight(1f),
                )
                else -> BoxWithConstraints(Modifier.weight(1f)) {
                    val per = (maxHeight / VOLUME).toInt().coerceAtLeast(1)
                    val shown = list.drop(state.page * per).take(per)
                    val wide = with(LocalDensity.current) { 68.dp.roundToPx() }
                    LaunchedEffect(list.size, per) { pages = (list.size + per - 1) / per; state.page = state.page.coerceIn(0, pages - 1) }
                    LaunchedEffect(shown.map { it.path }) { covers = model.covers(shown, wide) }
                    Column { for (v in shown) VolumeRow(v, covers[v.key]) { model.go(Screen.Book(v.key)) } }
                }
            }
            if (!list.isNullOrEmpty()) Turner(state.page, pages, middle = "${state.page + 1} / $pages   ${list.size} ${if (list.size == 1) "BOOK" else "BOOKS"}", onTurn = turn)
        }
        if (pairing) PairSheet(model) { pairing = false }
        if (sorting) Sheet("Sort", { sorting = false }) {
            for ((by, name) in ORDERS) PaperButton(name, Modifier.fillMaxWidth(), filled = by == sort) { model.change(model.prefs.copy(sort = by)); state.page = 0; sorting = false }
        }
        if (choosing) FolderSheet(folders, state.folder, { choosing = false }) { state.folder = it; state.page = 0; choosing = false }
    }
}

@Composable
private fun Permission(model: AppModel, modifier: Modifier) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) model.lookForBooks(now = true) else model.toast = "Without this, only Pawn's library is here. You can allow it in the device's settings."
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(460.dp).brackets().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.m)) {
            PaperText("YOUR OWN SHELF", PaperType.title)
            PaperText("Read the EPUB and PDF files on this device here, and mark them as you mark articles. For that the app has to see the device's files.")
            PaperText("Files stay where they are and are never changed. Pawn learns about a book when you first mark it: then it gets your marks and the book's text, chapter by chapter. A switch in each book keeps it out.", PaperType.micro)
            PaperButton("Let it look", filled = true, icon = Icon.Folder) {
                if (Shelves.byDialog) ask.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                else runCatching { context.startActivity(Shelves.settings(context)) }.onFailure { model.toast = "Allow access to all files for Pawn Reader in the device's settings." }
            }
        }
    }
}

@Composable
private fun FolderSheet(folders: List<Pair<String, Int>>, value: String, onClose: () -> Unit, onPick: (String) -> Unit) = Sheet("Folder", onClose) {
    fun count(f: String) = folders.filter { it.first == f || it.first.startsWith("$f/") }.sumOf { it.second }
    // A folder that only holds other folders is worth choosing too, unless it is the whole device.
    val all = remember(folders) {
        val parents = folders.map { it.first.substringBeforeLast('/') }.groupBy { it }.filter { it.value.size > 1 }.keys
        (folders.map { it.first } + parents).distinct().filter { it in folders.map { f -> f.first } || count(it) < folders.sumOf { f -> f.second } }.sorted()
    }
    var page by remember { mutableIntStateOf((all.indexOf(value).coerceAtLeast(0)) / FOLDERS) }
    PaperButton("Every folder", Modifier.fillMaxWidth(), filled = value.isEmpty()) { onPick("") }
    for (f in all.drop(page * FOLDERS).take(FOLDERS)) {
        val n = count(f)
        Row(Modifier.fillMaxWidth().height(44.dp).then(if (f == value) Modifier.background(Paper.Ink) else Modifier).tap(f) { onPick(f) }.padding(horizontal = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            PaperText(f.removePrefix(DEVICE).removePrefix("/storage/").trim('/').ifEmpty { "Top folder" }, PaperType.body, Modifier.weight(1f), lines = 1, invert = f == value)
            PaperText("$n", PaperType.label, invert = f == value)
        }
    }
    val pages = (all.size + FOLDERS - 1) / FOLDERS
    if (pages > 1) Turner(page, pages) { page = (page + it).coerceIn(0, pages - 1) }
}

@Composable
private fun VolumeRow(v: Volume, cover: Bitmap?, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(VOLUME).tap(v.title, onTap = onOpen).drawBehind { drawLine(Paper.Mist, Offset(16.dp.toPx(), size.height), Offset(size.width - 16.dp.toPx(), size.height), 1.dp.toPx()) }
            .padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically,
    ) {
        BookCover(cover, v.key, Modifier.width(62.dp).fillMaxHeight())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            PaperText(v.title, PaperType.name, lines = 2)
            PaperText(listOf(v.format.name, v.author.take(60), size(v.size), v.folder.substringAfterLast('/')).filter { it.isNotBlank() }.joinToString(" / "), PaperType.micro, lines = 1)
            if (v.share > 0.004f) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) { Meter(v.share, Modifier.width(180.dp)); PaperText("${(v.share * 100).roundToInt()} %", PaperType.micro) }
        }
        if (v.marks > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) { PaperIcon(Icon.Pen, size = 16.dp); PaperText("${v.marks}", PaperType.label) }
        if (v.linked || v.keptOut) (if (v.linked) "Linked to Pawn" else "Kept out of Pawn").let { what ->
            PaperIcon(if (v.linked) Icon.Linked else Icon.KeptOut, Modifier.semantics { contentDescription = what }, size = 22.dp)
        }
    }
}

private fun size(bytes: Long) = when { bytes <= 0 -> ""; bytes < 1_000_000 -> "${bytes / 1000} KB"; else -> "${bytes / 1_000_000} MB" }
