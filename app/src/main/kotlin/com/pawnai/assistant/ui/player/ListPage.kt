package com.pawnai.assistant.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.sdk.PlaylistEntry
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudDialog
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLoading
import com.pawnai.assistant.ui.hud.HudMenu
import com.pawnai.assistant.ui.hud.HudMenuItem
import com.pawnai.assistant.ui.hud.HudShape
import com.pawnai.assistant.ui.hud.HudState
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.NeonTitle
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.coverBackdrop
import com.pawnai.assistant.ui.hud.neonGlow
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.Navigator
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add

/** An album, a playlist, a show…: its cover on top, then its tracks. */
@Composable
fun ListPage(model: PlayerModel, source: Source, nav: Navigator) {
    val list = model.listing(source)
    TrackList(model, list, nav) { Header(model, list) }
}

/** What the title bar of a [ListPage] offers. */
@Composable
fun ListMenu(model: PlayerModel, source: Source, nav: Navigator) {
    val list = model.listing(source)
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<List<String>?>(null) }
    val scope = rememberCoroutineScope()
    val mine = (source as? Source.List)?.takeIf { !it.liked }
    val name = model.playlists.firstOrNull { it.id == mine?.id }?.name ?: source.title
    picking?.let { PlaylistSheet(model, it, source.title) { picking = null } }
    if (naming && mine != null) NameDialog("Rename", name, { naming = false }) { naming = false; model.renamePlaylist(mine.id, it) }
    if (deleting && mine != null) HudDialog("Delete \"$name\"?", { deleting = false }, "Delete", { deleting = false; model.deletePlaylist(mine.id) { nav.back() } }, danger = true) {
        HudText("The playlist goes for good, on every device. Its tracks stay in the library.")
    }
    Box {
        HudIconButton(HudIcons.More, "Options") { open = true }
        HudMenu(open, { open = false }) {
            fun act(block: () -> Unit) { open = false; block() }
            HudMenuItem("Play next", HudIcons.Next) { act { scope.launch { model.enqueue(list.all(), next = true) } } }
            HudMenuItem("Add to the queue", HudIcons.Queue) { act { scope.launch { model.enqueue(list.all(), next = false) } } }
            HudMenuItem("Add to a playlist", HudIcons.Plus) { act { scope.launch { picking = list.all().map { it.track.itemId } } } }
            if (mine != null) {
                HudMenuItem("Rename", HudIcons.Edit) { act { naming = true } }
                HudMenuItem("Delete", HudIcons.Trash, color = Pawn.Fault) { act { deleting = true } }
            }
        }
    }
}

@Composable
private fun Header(model: PlayerModel, list: Listing) {
    val source = list.source
    val art = Art.of(source).let { a -> if (a.url.isEmpty()) a.copy(url = list.rows.firstOrNull { it.item.track.coverUrl.isNotEmpty() }?.item?.track?.coverUrl.orEmpty()) else a }
    val tint = rememberTint(art)
    val saved by model.app.downloads.items.collectAsState()
    val name = (source as? Source.List)?.let { s -> model.playlists.firstOrNull { it.id == s.id }?.name } ?: source.title
    Column(Modifier.fillMaxWidth().coverBackdrop(tint).padding(horizontal = Space.l, vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.neonGlow(tint, HudShape, 9.dp)) { Cover(art, size = 188.dp, edge = tint.copy(alpha = 0.8f)) }
        NeonTitle(name, Modifier.padding(top = Space.l), HudType.display, Pawn.Hot, maxLines = 3, textAlign = TextAlign.Center)
        HudText(
            listOf(source.sub, if (list.total > 0) "${list.total} tracks" else "", if (list.seconds > 0 && !list.more) hudLength(list.seconds) else "").filter { it.isNotEmpty() }.joinToString(" · "),
            Modifier.padding(top = Space.xs), Pawn.Muted, HudType.small,
        )
        Row(Modifier.padding(top = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            val ready = list.rows.isNotEmpty()
            HudButton("Play", filled = true, enabled = ready, icon = HudIcons.Play) { model.play(source) }
            HudButton("Shuffle", enabled = ready, icon = HudIcons.Shuffle) { model.play(source, shuffle = true) }
            val all = ready && list.rows.all { saved[it.item.track.itemId]?.done == true }
            HudIconButton(
                if (all) HudIcons.Downloaded else HudIcons.Download, if (all) "Remove from this phone" else "Download all",
                tint = if (all) Pawn.Speak else Pawn.Cyan, enabled = ready && source != Source.Downloaded,
            ) { if (all) model.removeDownloads(list.rows.map { it.item.track }) else model.download(source) }
        }
    }
}

/** Above a plain list: its order, and playing it. */
@Composable
fun TrackTools(model: PlayerModel, list: Listing) = Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
    SortButton(Sort.entries, list.sort, { it.title }) { list.sort(it) }
    Spacer(Modifier.weight(1f))
    val ready = list.rows.isNotEmpty()
    HudIconButton(HudIcons.Shuffle, "Shuffle all", enabled = ready) { model.play(list.source, shuffle = true) }
    HudIconButton(HudIcons.Play, "Play all", enabled = ready) { model.play(list.source) }
}

/** The tracks of [list], more of them as the end comes near; a playlist's can be dragged and swiped away. */
@Composable
fun TrackList(model: PlayerModel, list: Listing, nav: Navigator, header: (@Composable () -> Unit)? = null) {
    val now = rememberOnNow(model.app)
    val state = rememberLazyListState()
    val saved by model.app.downloads.items.collectAsState()
    // Downloads come and go under the page that lists them.
    LaunchedEffect(list, if (list.source == Source.Downloaded) saved.keys else Unit) { list.refresh(force = list.source == Source.Downloaded) }
    var menu by remember { mutableStateOf<PlaylistEntry?>(null) }
    val id = (list.source as? Source.List)?.id
    menu?.let { row ->
        TrackSheet(
            model, row.item, { menu = null }, { s -> nav.open(Dest.Music(s)) },
            extra = if (id != null && list.editable) MenuExtra("Remove from this playlist") { model.removeFromPlaylist(id, row) } else null,
        )
    }
    val order = rememberReorder(
        state,
        onMove = { key, over ->
            val rows = list.rows.toMutableList()
            val from = rows.indexOfFirst { it.entryId == key }
            val to = rows.indexOfFirst { it.entryId == over }
            if (from >= 0 && to >= 0) { rows.add(to, rows.removeAt(from)); list.rows = rows }
        },
        onDrop = { key -> if (id != null) list.rows.indexOfFirst { it.entryId == key }.let { at -> if (at >= 0) model.moveInPlaylist(id, key as String, list.rows.getOrNull(at - 1)?.entryId.orEmpty()) } },
    )
    val near by remember(list) { derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > list.rows.size - 15 } }
    LaunchedEffect(near, list.rows.size) { if (near) list.loadMore() }
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(bottom = Space.xl)) {
        if (header != null) item("header") { header() }
        if (list.offline && list.rows.isNotEmpty()) item("offline") { HudText("Pawn cannot be reached: these are the ones on this phone.", Modifier.padding(horizontal = Space.l, vertical = Space.s), Pawn.Amber, HudType.small) }
        itemsIndexed(list.rows, key = { _, r -> r.entryId }, contentType = { _, _ -> Reorder.ROW }) { i, row ->
            SwipeAway({ id?.let { model.removeFromPlaylist(it, row) } }, Modifier.reordered(order, row.entryId), enabled = id != null && list.editable) {
                TrackRow(
                    model, row.item, now, Modifier.background(Pawn.Void), number = if (list.source is Source.Album) i + 1 else 0, onMenu = { menu = row },
                    trailing = if (id != null && list.editable) { { DragHandle(order, row.entryId) } } else null,
                ) { model.play(list.source, i) }
            }
        }
        if (list.loading) item("busy") { HudLoading() }
        else if (list.rows.isEmpty()) item("empty") {
            if (list.offline) HudState("Pawn cannot be reached", icon = HudIcons.Offline, color = Pawn.Amber, detail = "None of this is on this phone.", action = "Try again") { list.refresh(force = true) }
            else HudState(
                if (list.source == Source.Downloaded) "Nothing on this phone yet" else "Nothing here yet", icon = list.source.icon,
                detail = if (list.source == Source.Downloaded) "Download an album or a playlist and it plays without a connection." else if (id != null) "Long-press any track and choose \"Add to a playlist\"." else "",
            )
        }
    }
}
