package com.pawnai.assistant.ui.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudField
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLoading
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudState
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.Navigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map

private enum class Look(val title: String) { ALL("All"), SONGS("Songs"), ALBUMS("Albums"), ARTISTS("Artists"), PLAYLISTS("Playlists"), PODCASTS("Podcasts"), ARTICLES("Articles") }

private fun Look.takes(t: Track) = when (this) {
    Look.ALL -> true
    Look.SONGS -> t.kind == "audio" && t.podcast.isEmpty()
    Look.PODCASTS -> t.podcast.isNotEmpty()
    Look.ARTICLES -> t.kind != "audio"
    else -> false
}

/** Finds as you type: by name first, then by meaning (the server's index). Without a server, what is on this phone. */
@Composable
fun SearchPage(model: PlayerModel, nav: Navigator) {
    var query by rememberSaveable { mutableStateOf("") }
    var look by rememberSaveable { mutableStateOf(Look.ALL) }
    var found by remember { mutableStateOf<List<LibraryEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<LibraryEntry?>(null) }
    val now = rememberOnNow(model.app)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val q = query.trim()
    menu?.let { TrackSheet(model, it, { menu = null }, { s -> nav.open(Dest.Music(s)) }) }
    LaunchedEffect(Unit) { model.refresh(); if (query.isEmpty()) { delay(150); runCatching { focus.requestFocus() } } }
    LaunchedEffect(q) {
        if (q.length < 2) { found = emptyList(); busy = false; return@LaunchedEffect }
        busy = true
        delay(280)
        val page = model.app.library.items(query = q, limit = 60)
        offline = page == null
        found = page?.items ?: model.app.downloads.items.value.values.map { it.track }
            .filter { t -> listOf(t.title, t.artist, t.album, t.podcast, t.collection).any { it.contains(q, ignoreCase = true) } }.map { LibraryEntry(it, true, it.startS) }
        busy = false
    }
    fun open(s: Source) { keyboard?.hide(); model.remember(q); nav.open(Dest.Music(s)) }
    Column(Modifier.fillMaxSize()) {
        HudField(
            query, { query = it }, Modifier.padding(horizontal = Space.l), placeholder = "songs, shows, articles", singleLine = true, icon = HudIcons.Search, focus = focus,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); model.remember(q) }),
            trailing = { if (query.isNotEmpty()) HudIconButton(HudIcons.Close, "Clear", tint = Pawn.Muted, size = 16.dp) { query = ""; runCatching { focus.requestFocus() } } },
        )
        if (q.length < 2) {
            LazyColumn {
                if (model.searches.isNotEmpty()) item { ShelfHeader("last searches") }
                items(model.searches, key = { it }) { s ->
                    HudRow(s, Modifier.padding(start = Space.l), leading = { HudIcon(HudIcons.Search, null, tint = Pawn.Muted, size = 16.dp) }, trailing = { HudIconButton(HudIcons.Close, "Forget $s", tint = Pawn.Muted, size = 14.dp) { model.forget(s) } }) { query = s }
                }
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Look.entries.forEach { l -> HudChoice(l.title, l == look) { look = l } }
        }
        fun groups(by: String, l: Look) = if (look == Look.ALL || look == l) model.groups[by].orEmpty().filter { it.name.contains(q, true) || it.sub.contains(q, true) }.map { Source.of(by, it) } else emptyList()
        val sources = buildList {
            addAll(groups("artist", Look.ARTISTS)); addAll(groups("album", Look.ALBUMS)); addAll(groups("show", Look.PODCASTS))
            if (look == Look.ALL || look == Look.PLAYLISTS) addAll(model.playlists.filter { it.name.contains(q, true) }.map { Source.of(it) })
        }.let { if (look == Look.ALL) it.take(6) else it }
        val tracks = found.filter { look.takes(it.track) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xl)) {
            if (offline) item("offline") { HudText("Pawn cannot be reached: looking on this phone only.", Modifier.padding(horizontal = Space.l, vertical = Space.xs), Pawn.Amber, HudType.small) }
            items(sources, key = { it.key }) { s -> SourceRow(Art.of(s), s.title, listOf(s.kind, s.sub).filter { it.isNotEmpty() }.joinToString(" · ")) { open(s) } }
            itemsIndexed(tracks, key = { _, e -> e.track.itemId }) { _, e -> TrackRow(model, e, now, onMenu = { menu = e }) { keyboard?.hide(); model.remember(q); model.play(listOf(e)) } }
            if (busy) item("busy") { HudLoading("searching") }
            else if (sources.isEmpty() && tracks.isEmpty()) item("none") { HudState("Nothing for \"$q\"", icon = HudIcons.Search, detail = if (look != Look.ALL) "Try \"All\"." else "") }
        }
    }
}
