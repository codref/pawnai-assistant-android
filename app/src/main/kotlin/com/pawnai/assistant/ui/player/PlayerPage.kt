package com.pawnai.assistant.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.playback.HistoryEntry
import com.pawnai.assistant.playback.PlaybackSettings
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.sdk.tidyTitle
import com.pawnai.assistant.skills.radio.Station
import com.pawnai.assistant.skills.radio.TuneIn
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLine
import com.pawnai.assistant.ui.hud.HudLoading
import com.pawnai.assistant.ui.hud.HudMenu
import com.pawnai.assistant.ui.hud.HudMenuItem
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudState
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.hudPanel
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.Navigator
import com.pawnai.assistant.ui.nav.SettingsPage
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add

/** The Player page of the pager: what to play next. What is playing sits in the mini player under it. */
@Composable
fun PlayerPage(model: PlayerModel, nav: Navigator, active: Boolean, modifier: Modifier = Modifier) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(active) { if (active) model.refresh() }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.xs, top = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            TABS.forEachIndexed { i, name -> HudChoice(name, tab == i) { tab = i } }
            Spacer(Modifier.weight(1f))
            if (model.offline) HudIcon(HudIcons.Offline, "Pawn cannot be reached", tint = Pawn.Amber, size = 18.dp)
            HudIconButton(HudIcons.Search, "Search the library") { nav.open(Dest.Search) }
        }
        when (tab) {
            0 -> HomeTab(model, nav, onLibrary = { tab = 1 }, onRadio = { tab = 2 })
            1 -> LibraryTab(model, nav)
            else -> RadioTab(model)
        }
    }
}

private val TABS = listOf("HOME", "LIBRARY", "RADIO")

@Composable
private fun HomeTab(model: PlayerModel, nav: Navigator, onLibrary: () -> Unit, onRadio: () -> Unit) {
    val app = model.app
    val now = rememberOnNow(app)
    val history by app.playback.history.entries.collectAsState()
    val config by app.playbackSettings.config.collectAsState()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<LibraryEntry?>(null) }
    menu?.let { TrackSheet(model, it, { menu = null }, { s -> nav.open(Dest.Music(s)) }) }
    val overview = model.overview
    if (!model.linked) {
        HudState(
            "Your library lives on pawn-server", Modifier.padding(top = Space.xl), HudIcons.Library, detail = "Link this phone to it to play your music, podcasts and articles. The radio works without.",
            action = "Link this phone", onAction = { nav.open(Dest.Setting(SettingsPage.PHONE_BRIDGE)) },
        )
        return
    }
    if (overview == null) {
        if (model.loading) HudLoading("reading the library", Modifier.padding(top = Space.xl))
        else HudState(
            "Pawn cannot be reached", Modifier.padding(top = Space.xl), HudIcons.Offline, Pawn.Amber, detail = "What is on this phone still plays.",
            action = "Try again", onAction = { model.refresh(force = true) },
        )
        Downloads(model, nav, now)
        return
    }
    fun open(s: Source) = nav.open(Dest.Music(s))
    val played = remember(history) { history.filterNot { it.radio }.take(12) }
    val albums = model.groups["album"].orEmpty()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xl)) {
        item("quick") { Quick(model, nav) }
        if (overview.resume.isNotEmpty()) item("resume") {
            ShelfHeader("continue")
            Shelf {
                items(overview.resume, key = { it.track.itemId }) { e ->
                    val s = e.track.seconds ?: 0.0
                    Tile(
                        Art.of(e.track), e.track.name, e.length(), 132.dp, active = now.itemId == e.track.itemId,
                        progress = if (s > 0) (e.positionS / s).toFloat() else 0f, onLongClick = { menu = e },
                    ) { model.play(listOf(e)) }
                }
            }
        }
        if (played.isNotEmpty()) item("played") {
            ShelfHeader("recently played", "all") { nav.open(Dest.History) }
            Shelf {
                items(played, key = { it.key }) { h ->
                    Tile(Art(h.id, h.logo, "${h.album.ifEmpty { h.title }}|${h.artist}"), tidyTitle(h.title), h.artist, 112.dp, active = now.itemId == h.id) {
                        scope.launch { app.playback.replay(h)?.let { model.say(it) } }
                    }
                }
            }
        }
        if (model.episodes.isNotEmpty()) {
            item("episodes") { ShelfHeader("new episodes", "all") { open(Source.Shelf("podcasts")) } }
            items(model.episodes.take(4), key = { "e" + it.track.itemId }) { e -> TrackRow(model, e, now, onMenu = { menu = e }) { model.play(listOf(e)) } }
        }
        if (albums.isNotEmpty()) item("albums") {
            ShelfHeader("albums", "all", onLibrary)
            Shelf { items(albums.take(20), key = { it.id }) { g -> Source.of("album", g).let { s -> Tile(Art.of(s), g.name, g.sub, 132.dp) { open(s) } } } }
        }
        if (overview.collections.isNotEmpty()) item("collections") {
            ShelfHeader("collections")
            Shelf {
                items(overview.collections, key = { it.name }) { c ->
                    val s = Source.Folder(c.name, c.coverUrl)
                    Tile(Art.of(s), c.name, "${c.count} · ${hudLength(c.seconds)}", 132.dp) { open(s) }
                }
            }
        }
        val presets = config.presets.entries.toList()
        if (presets.isNotEmpty()) item("radio") {
            ShelfHeader("radio", "all", onRadio)
            Shelf { items(presets, key = { it.key }) { (name, id) -> StationTile(model, name.replaceFirstChar { it.uppercase() }, id) } }
        }
    }
}

/** The six doors most used: liked songs, downloads, playlists. */
@Composable
private fun Quick(model: PlayerModel, nav: Navigator) {
    val saved by model.app.downloads.items.collectAsState()
    val doors = buildList {
        model.playlists.sortedByDescending { it.liked }.take(5).forEach { add(Triple(Source.of(it) as Source, it.name, "${it.count} tracks")) }
        if (saved.isNotEmpty()) add(Triple(Source.Downloaded as Source, Source.Downloaded.title, "${saved.size} tracks"))
        model.overview?.shelves.orEmpty().filter { it.count > 0 }.forEach { add(Triple(Source.Shelf(it.id) as Source, Source.Shelf(it.id).title, "${it.count} · ${hudLength(it.seconds)}")) }
    }.distinctBy { it.first.key }.take(6)
    Column(Modifier.padding(start = Space.l, end = Space.l, top = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        doors.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                pair.forEach { (source, name, sub) ->
                    Row(Modifier.weight(1f).hudPanel().clickable { nav.open(Dest.Music(source)) }, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                            if (source.coverUrl.isNotEmpty()) Cover(Art.of(source), size = 52.dp) else HudIcon(source.icon, null, tint = if (source is Source.List && source.liked) Pawn.Fault else Pawn.Cyan)
                        }
                        Column(Modifier.padding(end = Space.s)) {
                            HudText(name, style = HudType.small, maxLines = 1)
                            HudText(sub, color = Pawn.Muted, style = HudType.micro, maxLines = 1)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Shelf(content: LazyListScope.() -> Unit) =
    LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m), content = content)

/** What this phone has, when that is all there is. */
@Composable
private fun Downloads(model: PlayerModel, nav: Navigator, now: OnNow) {
    val saved by model.app.downloads.items.collectAsState()
    if (saved.isEmpty()) return
    var menu by remember { mutableStateOf<LibraryEntry?>(null) }
    menu?.let { TrackSheet(model, it, { menu = null }, { s -> nav.open(Dest.Music(s)) }) }
    val rows = saved.values.sortedByDescending { it.atMs }.map { LibraryEntry(it.track, it.done, it.track.startS) }
    ShelfHeader("on this phone")
    LazyColumn { itemsIndexed(rows, key = { _, e -> e.track.itemId }) { i, e -> TrackRow(model, e, now, onMenu = { menu = e }) { model.play(rows, i) } } }
}

private enum class Section(val title: String) {
    PLAYLISTS("Playlists"), ALBUMS("Albums"), ARTISTS("Artists"), SONGS("Songs"), PODCASTS("Podcasts"), ARTICLES("Articles"), DOWNLOADED("Downloaded")
}

@Composable
private fun LibraryTab(model: PlayerModel, nav: Navigator) {
    var section by rememberSaveable { mutableStateOf(Section.PLAYLISTS) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Section.entries.forEach { s -> HudChoice(s.title, s == section, color = Pawn.Speak) { section = s } }
    }
    when (section) {
        Section.SONGS -> Tracks(model, nav, Source.Shelf("music"))
        Section.ARTICLES -> Tracks(model, nav, Source.Shelf("listen"))
        Section.DOWNLOADED -> Tracks(model, nav, Source.Downloaded)
        else -> Groups(model, nav, section)
    }
}

@Composable
private fun Tracks(model: PlayerModel, nav: Navigator, source: Source) = Column {
    TrackTools(model, model.listing(source))
    TrackList(model, model.listing(source), nav)
}

private enum class GroupSort(val title: String) { NAME("Name"), COUNT("Most tracks"), LENGTH("Longest") }

private class Card(val source: Source, val name: String, val sub: String, val count: Int, val seconds: Double)

@Composable
private fun Groups(model: PlayerModel, nav: Navigator, section: Section) {
    var sort by rememberSaveable { mutableStateOf(GroupSort.NAME) }
    var naming by remember { mutableStateOf(false) }
    val lists = section == Section.PLAYLISTS
    val by = when (section) { Section.ALBUMS -> "album"; Section.ARTISTS -> "artist"; else -> "show" }
    val cards = if (lists) model.playlists.map { Card(Source.of(it), it.name, "${it.count} tracks · ${hudLength(it.seconds)}", it.count, it.seconds) }
    else model.groups[by]?.map { g -> Card(Source.of(by, g), g.name, listOf(g.sub, "${g.count} " + if (by == "show") "episodes" else "tracks").filter { it.isNotEmpty() }.joinToString(" · "), g.count, g.seconds) }
    if (naming) NameDialog("New playlist", "", { naming = false }) { name -> naming = false; model.createPlaylist(name) { nav.open(Dest.Music(Source.of(it))) } }
    Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        SortButton(GroupSort.entries, sort, { it.title }) { sort = it }
        Spacer(Modifier.weight(1f))
        if (lists && !model.outdated) HudIconButton(HudIcons.Plus, "New playlist") { naming = true }
        HudIconButton(if (model.grid) HudIcons.Rows else HudIcons.Grid, if (model.grid) "Show as a list" else "Show as a grid") { model.useGrid(!model.grid) }
    }
    if (cards.isNullOrEmpty()) {
        when {
            model.loading -> HudLoading()
            cards == null && model.offline -> HudState("Pawn cannot be reached", icon = HudIcons.Offline, color = Pawn.Amber, detail = "Downloaded still works.", action = "Try again") { model.refresh(force = true) }
            model.outdated -> HudState("pawn-server is out of date", icon = HudIcons.Library, detail = "Albums, artists, podcasts and playlists come with its next update. Songs and articles are there already.")
            lists -> HudState("No playlists yet", icon = HudIcons.Playlist, action = "Make one") { naming = true }
            else -> HudState("Nothing here yet", icon = HudIcons.Library, detail = "Add music and podcasts from the Pawn portal.")
        }
        return
    }
    val sorted = when (sort) {
        GroupSort.NAME -> cards.sortedBy { it.name.lowercase() }
        GroupSort.COUNT -> cards.sortedByDescending { it.count }
        GroupSort.LENGTH -> cards.sortedByDescending { it.seconds }
    }.sortedByDescending { (it.source as? Source.List)?.liked == true }
    fun open(c: Card) = nav.open(Dest.Music(c.source))
    if (model.grid) BoxWithConstraints {
        val columns = (maxWidth / 168.dp).toInt().coerceAtLeast(2)
        val size = (maxWidth - Space.l * 2 - Space.m * (columns - 1)) / columns
        LazyVerticalGrid(
            GridCells.Fixed(columns), contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xl),
            horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.l),
        ) { items(sorted, key = { it.source.key }) { c -> Tile(Art.of(c.source), c.name, c.sub, size) { open(c) } } }
    } else LazyColumn(contentPadding = PaddingValues(bottom = Space.xl)) {
        items(sorted, key = { it.source.key }) { c -> SourceRow(Art.of(c.source), c.name, c.sub) { open(c) } }
    }
}

/** `NEWEST ▾`: tap for the other orders. */
@Composable
fun <T> SortButton(options: List<T>, value: T, name: (T) -> String, onSort: (T) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    HudButton(name(value), color = Pawn.Muted, quiet = true, icon = HudIcons.Sort) { open = true }
    HudMenu(open, { open = false }, Alignment.TopStart) { options.forEach { o -> HudMenuItem(name(o), selected = o == value) { open = false; onSort(o) } } }
}

@Composable
private fun StationTile(model: PlayerModel, name: String, id: String) {
    val scope = rememberCoroutineScope()
    val deck by model.app.playback.deck.collectAsState()
    val history by model.app.playback.history.entries.collectAsState()
    val known = history.firstOrNull { it.radio && it.id == id }
    Tile(Art("radio:$id", known?.logo.orEmpty(), "$name|radio"), known?.title ?: name, deck.radio?.takeIf { it.id == id }?.nowPlaying ?: known?.artist.orEmpty(), 112.dp, active = deck.radio?.id == id) {
        scope.launch { model.app.playback.replay(known ?: HistoryEntry(HistoryEntry.KIND_RADIO, id, name))?.let { model.say(it, fault = true) } }
    }
}

/** Presets, the last stations, and a search over TuneIn. */
@Composable
private fun RadioTab(model: PlayerModel) {
    val app = model.app
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val deck by app.playback.deck.collectAsState()
    val history by app.playback.history.entries.collectAsState()
    val config by app.playbackSettings.config.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Station>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val tuneIn = remember { TuneIn() }
    LaunchedEffect(query) {
        found = null
        if (query.trim().length < 2) return@LaunchedEffect
        delay(400)
        busy = true
        found = runCatching { withContext(Dispatchers.IO) { tuneIn.search(query.trim()) } }.getOrElse { if (it is CancellationException) throw it; model.say("TuneIn cannot be reached", fault = true); null }
        busy = false
    }
    fun play(id: String, name: String, logo: String = "") {
        focus.clearFocus()
        scope.launch { app.playback.replay(HistoryEntry(HistoryEntry.KIND_RADIO, id, name, logo = logo))?.let { model.say(it, fault = true) } }
    }
    fun preset(id: String, name: String) {
        val on = id in config.presets.values
        val presets = if (on) config.presets.filterValues { it != id } else config.presets + (name.lowercase().replace("=", " ") to id)
        app.playbackSettings.setPresets(PlaybackSettings.formatPresets(presets))
        model.say(if (on) "$name is no longer a preset" else "$name is a preset")
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xl)) {
        item("search") { HudLine(query, { query = it }, "find a station", Modifier.padding(horizontal = Space.l), HudIcons.Search) { focus.clearFocus() } }
        val hits = found
        if (busy) item("busy") { HudLoading("tuning") }
        if (hits != null) {
            if (hits.isEmpty()) item("none") { HudState("No station by that name", icon = HudIcons.Radio) }
            items(hits, key = { "s" + it.guideId }) { s -> StationRow(s.guideId, s.name, s.subtext, s.logo, deck, s.guideId in config.presets.values, { preset(s.guideId, s.name) }) { play(s.guideId, s.name, s.logo) } }
        } else {
            if (config.presets.isNotEmpty()) item("presets") { ShelfHeader("presets") }
            items(config.presets.entries.toList(), key = { "p" + it.key }) { (name, id) ->
                val h = history.firstOrNull { it.radio && it.id == id }
                StationRow(id, h?.title ?: name.replaceFirstChar { it.uppercase() }, h?.artist.orEmpty(), h?.logo.orEmpty(), deck, true, { preset(id, name) }) { play(id, h?.title ?: name, h?.logo.orEmpty()) }
            }
            val recent = history.filter { it.radio && it.id !in config.presets.values }
            if (recent.isNotEmpty()) item("recent") { ShelfHeader("last stations") }
            items(recent, key = { "r" + it.key }) { h -> StationRow(h.id, h.title, h.artist, h.logo, deck, false, { preset(h.id, h.title) }) { play(h.id, h.title, h.logo) } }
            if (config.presets.isEmpty() && recent.isEmpty()) item("empty") { HudState("No stations yet", icon = HudIcons.Radio, detail = "Look for one above, or say \"metti radio deejay\".") }
        }
    }
}

@Composable
private fun StationRow(id: String, name: String, sub: String, logo: String, deck: Deck, preset: Boolean, onPreset: () -> Unit, onClick: () -> Unit) {
    val on = deck.radio?.id == id
    HudRow(
        name, Modifier.padding(start = Space.l), subtitle = if (on) deck.radio?.nowPlaying.orEmpty().ifEmpty { sub } else sub, active = on, color = Pawn.Amber,
        leading = { Cover(Art("radio:$id", logo, "$name|radio")) },
        trailing = {
            if (on) PlayingBars(deck.playing, color = Pawn.Amber)
            HudIconButton(if (preset) HudIcons.HeartFull else HudIcons.Heart, if (preset) "Remove from the presets" else "Make it a preset", tint = if (preset) Pawn.Fault else Pawn.Muted, size = 18.dp, onClick = onPreset)
        },
        onClick = onClick,
    )
}

/** Everything played on this phone, newest first. */
@Composable
fun HistoryPage(model: PlayerModel) {
    val history by model.app.playback.history.entries.collectAsState()
    val now = rememberOnNow(model.app)
    val scope = rememberCoroutineScope()
    if (history.isEmpty()) { HudState("Nothing played on this phone yet", icon = HudIcons.Music); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xl)) {
        items(history, key = { it.key }) { h ->
            SwipeAway({ model.app.playback.history.remove(h.key) }) {
                HudRow(
                    if (h.radio) h.title else tidyTitle(h.title), Modifier.background(Pawn.Void).padding(horizontal = Space.l), subtitle = listOf(if (h.radio) "radio" else "", h.artist).filter { it.isNotEmpty() }.joinToString(" · "), active = !h.radio && now.itemId == h.id,
                    leading = { Cover(Art(if (h.radio) "radio:${h.id}" else h.id, h.logo, if (h.radio) "${h.title}|radio" else "${h.album.ifEmpty { h.title }}|${h.artist}")) },
                ) { scope.launch { model.app.playback.replay(h)?.let { model.say(it) } } }
            }
        }
    }
}
