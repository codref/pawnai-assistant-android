package com.pawnai.reader.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pawnai.reader.AppModel
import com.pawnai.reader.Screen
import com.pawnai.reader.Tab
import com.pawnai.reader.core.Act
import com.pawnai.reader.core.Activity
import com.pawnai.reader.core.activity
import com.pawnai.reader.ui.paper.BookCover
import com.pawnai.reader.ui.paper.Heading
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
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.TabStrip
import com.pawnai.reader.ui.paper.Tag
import com.pawnai.reader.ui.paper.Turner
import com.pawnai.reader.ui.paper.brackets
import com.pawnai.reader.ui.paper.tap
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val LINE = 78.dp

class HomeState { var page by mutableIntStateOf(0) }

@Composable
internal fun Tabs(model: AppModel) = TabStrip(
    listOf(Triple(Tab.HOME, "Home", Icon.Home), Triple(Tab.PAWN, "Pawn", Icon.Pawn), Triple(Tab.DEVICE, "Device", Icon.Tablet)), model.tab,
) { model.onTurn = null; model.tab = it }

/** What happened last, to any document, wherever it is from. */
@Composable
fun HomeScreen(model: AppModel, state: HomeState) {
    var all by remember { mutableStateOf<List<Activity>?>(null) }
    var pairing by remember { mutableStateOf(false) }
    var pages by remember { mutableIntStateOf(1) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    val turn = { by: Int -> state.page = (state.page + by).coerceIn(0, pages - 1) }
    DisposableEffect(Unit) { model.onTurn = turn; onDispose { model.onTurn = null } }
    val wide = with(LocalDensity.current) { 120.dp.roundToPx() }
    LaunchedEffect(model.revision) {
        val list = model.read { it.store.activity() } ?: return@LaunchedEffect
        cover = lastRead(list)?.volume?.let { v -> model.covers(listOf(v), wide)[v.key] }
        all = list
    }
    fun open(a: Activity) = model.go(a.item?.let { Screen.Reader(it.id) } ?: Screen.Book(a.volume!!.key))

    Box(Modifier.fillMaxSize().background(Paper.Sheet)) {
        Column {
            PaperBar("Home") {
                IconButton(Icon.Marks, "All marks", invert = true) { model.go(Screen.Marks) }
                IconButton(Icon.Sync, "Sync now", invert = true, on = model.progress != null, enabled = model.paired) { model.sync() }
                IconButton(Icon.Settings, "Settings", invert = true) { model.go(Screen.Settings) }
                IconButton(Icon.Lock, "Lock", invert = true) { model.lock() }
            }
            SyncLine(model) { pairing = true }
            Tabs(model)
            val list = all ?: return@Column
            if (list.isEmpty()) {
                Nothing("All quiet", "What you read and mark shows up here, from Pawn's library and from the books on this device.", Modifier.weight(1f))
                return@Column
            }
            lastRead(list)?.let { Continue(it, cover) { open(it) } }
            Heading("Latest activity", Modifier.padding(horizontal = Space.l))
            BoxWithConstraints(Modifier.weight(1f)) {
                val per = (maxHeight / LINE).toInt().coerceAtLeast(1)
                LaunchedEffect(list.size, per) { pages = (list.size + per - 1) / per; state.page = state.page.coerceIn(0, pages - 1) }
                Column { for (a in list.drop(state.page * per).take(per)) ActivityRow(a) { open(a) } }
            }
            Turner(state.page, pages, onTurn = turn)
        }
        if (pairing) PairSheet(model) { pairing = false }
    }
}

private fun lastRead(all: List<Activity>): Activity? = all.filter { (it.item?.lastRead ?: it.volume?.readAt.orEmpty()).isNotEmpty() && (it.volume?.here ?: true) }
    .maxByOrNull { (it.item?.lastRead ?: it.volume!!.readAt).take(19) }

private val Activity.title get() = item?.title ?: volume!!.title
private val Activity.share get() = item?.progress ?: volume!!.share
private val Activity.author get() = item?.let { listOf(it.site, it.author) }.orEmpty().ifEmpty { listOf(volume?.author.orEmpty()) }.filter { it.isNotBlank() }.joinToString(" / ")

/** The document last read, one tap from where it was left. */
@Composable
private fun Continue(a: Activity, cover: Bitmap?, onOpen: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
        Row(Modifier.fillMaxWidth().height(172.dp).tap(a.title, onTap = onOpen).brackets(22).padding(Space.m), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            BookCover(cover, a.item?.url ?: a.volume!!.key, Modifier.width(108.dp).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) { Source(a); PaperText(where(a).uppercase(), PaperType.micro, lines = 1) }
                PaperText(a.title, PaperType.name, lines = 2)
                PaperText(a.author, PaperType.micro, lines = 1)
                Box(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Meter(a.share, Modifier.weight(1f))
                    PaperText("${(a.share * 100).roundToInt()} %", PaperType.label)
                    PaperButton("Continue", filled = true, icon = Icon.Next, onTap = onOpen)
                }
            }
        }
    }
}

@Composable
private fun ActivityRow(a: Activity, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(LINE).tap(a.title, onTap = onOpen)
            .drawBehind {
                // Each line hangs on one trace, a node per event.
                val x = 102.dp.toPx()
                drawLine(Paper.Mist, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                drawRect(if (a.what == Act.ANSWERED) Paper.Ink else Paper.Sheet, Offset(x - 4.dp.toPx(), size.height / 2 - 4.dp.toPx()), androidx.compose.ui.geometry.Size(8.dp.toPx(), 8.dp.toPx()))
                drawRect(Paper.Ink, Offset(x - 4.dp.toPx(), size.height / 2 - 4.dp.toPx()), androidx.compose.ui.geometry.Size(8.dp.toPx(), 8.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(1.4.dp.toPx()))
            }.padding(start = Space.l, end = Space.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PaperText(stamp(a.at), PaperType.label, Modifier.width(82.dp), lines = 1)
        Box(Modifier.width(24.dp))
        Source(a)
        Column(Modifier.weight(1f).padding(horizontal = Space.m), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PaperText(a.title, PaperType.name, lines = 1)
            PaperText(a.author.ifBlank { where(a) }, PaperType.micro, lines = 1)
        }
        Tag(
            when (a.what) {
                Act.READ -> if (a.share >= 0.995f || a.item?.status == "read") "Read" else "Read ${(a.share * 100).roundToInt()} %"
                Act.MARKED -> if (a.count == 1) "1 mark" else "${a.count} marks"
                Act.ANSWERED -> if (a.count > 1) "${a.count} answers" else "Answer"
                Act.SAVED -> "Saved"
                Act.FOUND -> "New file"
            },
            filled = a.what == Act.ANSWERED,
        )
    }
}

private fun where(a: Activity) = when { a.item != null -> "From Pawn"; !a.volume!!.here -> "File gone, marks kept"; a.volume!!.linked -> "This device, linked to Pawn"; a.volume!!.keptOut -> "This device, kept out of Pawn"; else -> "This device" }

/** Where a document is from: Pawn, this device, or both joined. */
@Composable
private fun Source(a: Activity) {
    val icon = when { a.item != null -> Icon.Pawn; a.volume!!.linked -> Icon.Linked; a.volume!!.keptOut -> Icon.KeptOut; else -> Icon.Tablet }
    PaperIcon(icon, Modifier.semantics { contentDescription = where(a) }, size = 22.dp)
}

/** Short enough for a narrow column. */
private fun stamp(at: String): String {
    val t = runCatching { Instant.parse(if (at.endsWith("Z")) at else at + "Z") }.getOrNull() ?: return ""
    val d = Duration.between(t, Instant.now())
    return when {
        d.toMinutes() < 2 -> "NOW"
        d.toHours() < 1 -> "${d.toMinutes()} MIN"
        d.toHours() < 24 -> "${d.toHours()} H"
        d.toDays() < 7 -> "${d.toDays()} D"
        else -> DateTimeFormatter.ofPattern(if (d.toDays() < 300) "dd MMM" else "MMM yyyy", Locale.ENGLISH).withZone(ZoneId.systemDefault()).format(t).uppercase()
    }
}
