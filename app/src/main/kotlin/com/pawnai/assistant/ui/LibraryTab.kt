package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.playback.AndroidMediaLibrary
import com.pawnai.assistant.sdk.LibraryCollection
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.LibraryOverview
import com.pawnai.assistant.sdk.LibraryShelf
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a list shows: one collection, one shelf, or a search. */
data class Listing(val title: String, val collection: String = "", val shelf: String = "", val query: String = "")

/**
 * The Pawn library as the Player page browses it, read-only: the server owns the content and the
 * curation (portal), this phone lists it and builds a queue. Nothing is cached beyond the screen.
 */
class LibraryBrowser(val library: AndroidMediaLibrary, private val scope: CoroutineScope) {
    var overview by mutableStateOf<LibraryOverview?>(null); private set
    var listing by mutableStateOf<Listing?>(null); private set
    var entries by mutableStateOf<List<LibraryEntry>>(emptyList()); private set
    var total by mutableStateOf(0); private set
    var loading by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var search by mutableStateOf("")
    private var job: Job? = null

    val linked get() = library.linked()
    val more get() = listing != null && entries.size < total

    fun refresh() {
        if (!linked) return
        job?.cancel()
        job = scope.launch {
            loading = true
            val got = library.overview()
            failed = got == null
            if (got != null) overview = got
            loading = false
        }
    }

    fun open(l: Listing) {
        job?.cancel()
        listing = l; entries = emptyList(); total = 0; failed = false
        loadMore()
    }

    fun back() {
        job?.cancel()
        listing = null; entries = emptyList(); total = 0; search = ""; loading = false
        if (overview == null) refresh()
    }

    fun loadMore() {
        val l = listing ?: return
        if (loading && job?.isActive == true) return
        job = scope.launch {
            loading = true
            val page = library.items(l.collection, l.shelf, l.query, offset = entries.size, limit = PAGE)
            if (listing == l) {
                failed = page == null
                if (page != null) { entries = entries + page.items; total = page.total }
            }
            loading = false
        }
    }

    /** Everything in the listing, up to the server's queue cap (for play all / queue all). */
    suspend fun all(): List<LibraryEntry> {
        val l = listing ?: return entries
        job?.cancel()
        var got = entries
        while (got.size < total && got.size < MAX_QUEUE) {
            val page = library.items(l.collection, l.shelf, l.query, offset = got.size, limit = PAGE) ?: break
            if (page.items.isEmpty()) break
            got = got + page.items
        }
        if (listing == l) entries = got
        loading = false
        return got.take(MAX_QUEUE)
    }

    private companion object {
        const val PAGE = 50
        const val MAX_QUEUE = 100
    }
}

/** What the LIBRARY tab can ask of the player (PlayerScreen runs them and shows the notice). */
class LibraryActions(
    val play: (entries: List<LibraryEntry>) -> Unit,
    val next: (LibraryEntry) -> Unit,
    val add: (entries: List<LibraryEntry>) -> Unit,
    val playAll: (shuffle: Boolean) -> Unit,
    val queueAll: () -> Unit,
)

/** The LIBRARY tab's rows, inside the Player page's list. */
fun LazyListScope.libraryTab(b: LibraryBrowser, st: PlaybackState, busy: String, act: LibraryActions) {
    if (!b.linked) {
        item { HudLabel("not linked to pawn · settings › phone bridge", size = 11.sp) }
        return
    }
    item(key = "lib:search") { SearchField(b) }
    val l = b.listing
    if (l == null) root(b, st, busy, act) else listing(b, l, st, busy, act)
}

private fun LazyListScope.root(b: LibraryBrowser, st: PlaybackState, busy: String, act: LibraryActions) {
    val o = b.overview
    if (o == null) {
        item(key = "lib:state") {
            if (b.failed) {
                HudButton("pawn unreachable · retry", color = Pawn.Amber) { b.refresh() }
            } else {
                HudLabel("loading…", size = 11.sp)
            }
        }
        return
    }
    if (o.resume.isNotEmpty()) {
        item(key = "lib:h:resume") { HudLabel("continue", size = 10.sp) }
        items(o.resume, key = { "lib:r:" + it.track.itemId }) { e ->
            EntryRow(e, now = isNow(st, e), loading = busy == e.track.itemId, showCollection = true, onPlay = { act.play(listOf(e)) }, onNext = { act.next(e) }, onAdd = { act.add(listOf(e)) })
        }
    }
    val shelves = o.shelves.filter { it.count > 0 }
    if (shelves.isNotEmpty()) {
        item(key = "lib:h:shelves") { HudLabel("shelves", size = 10.sp) }
        items(shelves, key = { "lib:s:" + it.id }) { s -> ShelfRow(s) { b.open(Listing(shelfTitle(s.id), shelf = s.id)) } }
    }
    item(key = "lib:h:cols") { HudLabel(if (o.collections.isEmpty()) "no collections yet · make them in the portal" else "collections", size = 10.sp) }
    items(o.collections, key = { "lib:c:" + it.name }) { c -> CollectionRow(c) { b.open(Listing(c.name, collection = c.name)) } }
}

private fun LazyListScope.listing(b: LibraryBrowser, l: Listing, st: PlaybackState, busy: String, act: LibraryActions) {
    item(key = "lib:head") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", color = Pawn.Cyan, fontSize = 22.sp, modifier = Modifier.clickable { b.back() }.padding(end = 10.dp))
                Column(Modifier.weight(1f)) {
                    Text(l.title, color = Pawn.Text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val secs = b.entries.sumOf { it.track.seconds ?: 0.0 }
                    val sub = listOfNotNull(
                        if (b.total > 0) "${b.total} items" else null,
                        if (secs > 0 && !b.more) hudClock(secs) else null,
                    ).joinToString(" · ")
                    if (sub.isNotEmpty()) HudLabel(sub, size = 10.sp)
                }
            }
            if (b.entries.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton("play all", enabled = busy.isEmpty()) { act.playAll(false) }
                    HudButton("shuffle", enabled = busy.isEmpty()) { act.playAll(true) }
                    if (st.source == PlaybackSource.MEDIA) HudButton("queue all", enabled = busy.isEmpty()) { act.queueAll() }
                }
            }
        }
    }
    itemsIndexed(b.entries, key = { i, e -> "lib:e:$i:" + e.track.itemId }) { i, e ->
        EntryRow(
            e, now = isNow(st, e), loading = busy == e.track.itemId, showCollection = l.collection.isEmpty(),
            onPlay = { act.play(b.entries.drop(i)) }, onNext = { act.next(e) }, onAdd = { act.add(listOf(e)) },
        )
    }
    item(key = "lib:tail") {
        when {
            b.failed -> HudButton("pawn unreachable · retry", color = Pawn.Amber) { b.loadMore() }
            b.more -> {
                LaunchedEffect(b.entries.size) { b.loadMore() }
                HudLabel("loading…", size = 10.sp)
            }
            b.loading -> HudLabel("loading…", size = 10.sp)
            b.entries.isEmpty() -> HudLabel(if (l.query.isNotEmpty()) "nothing found" else "empty", size = 11.sp)
        }
    }
}

private fun isNow(st: PlaybackState, e: LibraryEntry) =
    st.source == PlaybackSource.MEDIA && st.queue.getOrNull(st.index)?.itemId == e.track.itemId

private fun shelfTitle(id: String) = when (id) {
    "listen" -> "Listen"
    "music" -> "Music"
    else -> id.replaceFirstChar { it.uppercase() }
}

@Composable
private fun SearchField(b: LibraryBrowser) {
    Row(
        Modifier.fillMaxWidth()
            .border(1.dp, Pawn.CyanDim.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⌕", color = Pawn.Cyan, fontSize = 14.sp, modifier = Modifier.padding(end = 8.dp))
        Box(Modifier.weight(1f)) {
            if (b.search.isEmpty()) Text("search the library", color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            BasicTextField(
                value = b.search,
                onValueChange = { b.search = it },
                singleLine = true,
                textStyle = TextStyle(color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                cursorBrush = SolidColor(Pawn.Cyan),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (b.search.isNotEmpty()) Text("✕", color = Pawn.Muted, fontSize = 13.sp, modifier = Modifier.clickable { b.back() }.padding(start = 8.dp))
    }
}

@Composable
private fun ShelfRow(s: LibraryShelf, onOpen: () -> Unit) {
    val (title, hint) = when (s.id) {
        "listen" -> "Listen" to "narrated articles"
        "music" -> "Music" to "your uploads"
        else -> shelfTitle(s.id) to ""
    }
    BrowseRow(title, listOf(hint, "${s.count}", if (s.seconds > 0) hudClock(s.seconds) else "").filter { it.isNotBlank() }.joinToString(" · "), Pawn.Cyan, onOpen)
}

@Composable
private fun CollectionRow(c: LibraryCollection, onOpen: () -> Unit) {
    val tint = runCatching { Color(android.graphics.Color.parseColor(c.color)) }.getOrNull() ?: Pawn.Cyan
    BrowseRow(c.name, listOf("${c.count} items", if (c.seconds > 0) hudClock(c.seconds) else "").filter { it.isNotBlank() }.joinToString(" · "), tint, onOpen)
}

@Composable
private fun BrowseRow(title: String, sub: String, tint: Color, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Pawn.Panel, RoundedCornerShape(4.dp))
            .border(1.dp, Pawn.CyanDim.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
            .clickable(onClick = onOpen)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).height(44.dp).background(tint, RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(title, color = Pawn.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, color = Pawn.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("›", color = Pawn.Cyan, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 10.dp))
    }
}

@Composable
private fun EntryRow(
    e: LibraryEntry, now: Boolean, loading: Boolean, showCollection: Boolean,
    onPlay: () -> Unit, onNext: () -> Unit, onAdd: () -> Unit,
) {
    val t = e.track
    Row(
        Modifier.fillMaxWidth()
            .background(if (now) Pawn.Cyan.copy(alpha = 0.08f) else Pawn.Panel, RoundedCornerShape(4.dp))
            .border(1.dp, if (now) Pawn.Cyan else Pawn.CyanDim.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
            .clickable(enabled = !loading && !now, onClick = onPlay)
            .padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (now) "▶" else if (t.kind == "audio") "♪" else "¶", color = if (e.ready) Pawn.Cyan else Pawn.Amber, fontFamily = FontFamily.Monospace, modifier = Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title.ifEmpty { t.itemId }, color = if (now) Pawn.Cyan else Pawn.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val dur = t.seconds?.takeIf { it > 0 }
            val hint = when {
                loading -> "starting…"
                now -> "playing now"
                !e.ready && e.narrationStatus.isNotBlank() && e.narrationStatus != "failed" -> "narrating… (${e.narrationStatus})"
                !e.ready -> "narrate & play"
                dur != null && e.positionS > 5 && e.positionS < dur - 10 -> "resume from ${hudClock(e.positionS)} / ${hudClock(dur)}"
                else -> listOfNotNull(
                    t.artist.takeIf { it.isNotBlank() },
                    t.collection.takeIf { showCollection && it.isNotBlank() },
                    dur?.let(::hudClock),
                ).joinToString(" · ")
            }
            if (hint.isNotBlank()) Text(hint, color = if (loading || !e.ready) Pawn.Amber else Pawn.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.ready && dur != null && e.positionS > 5) {
                LinearProgressIndicator(
                    progress = { (e.positionS / dur).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp, end = 8.dp).height(2.dp),
                    color = Pawn.Cyan, trackColor = Pawn.CyanDim,
                )
            }
        }
        RowIcon("⤵", enabled = !loading, onClick = onNext)
        RowIcon("+", enabled = !loading, onClick = onAdd)
    }
}
