package com.pawnai.assistant.ui.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.LibraryGroup
import com.pawnai.assistant.sdk.LibraryOverview
import com.pawnai.assistant.sdk.LibraryPage
import com.pawnai.assistant.sdk.Playlist
import com.pawnai.assistant.sdk.PlaylistEntry
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.sdk.name
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A line that comes and goes above the mini player; [act] takes back what it tells. */
data class Notice(val text: String, val action: String = "", val fault: Boolean = false, val act: (() -> Unit)? = null)

enum class Sort(val wire: String, val title: String) {
    SAVED("saved", "Newest"), TITLE("title", "Title"), ARTIST("artist", "Artist"), PLAYED("played", "Last played")
}

/** One list as a page shows it. Remembered while the app lives, so going back is instant. */
class Listing(val source: Source, private val model: PlayerModel) {
    var rows by mutableStateOf<List<PlaylistEntry>>(emptyList())
    var total by mutableStateOf(0)
    var loading by mutableStateOf(false)
        private set
    /** Could not be reached: [rows] are what this phone has. */
    var offline by mutableStateOf(false)
        private set
    var sort by mutableStateOf(Sort.SAVED)
        private set
    private var job: Job? = null
    private var loadedAt = 0L

    val more: Boolean get() = rows.size < total && !offline
    val sortable: Boolean get() = source is Source.Shelf || source == Source.Downloaded
    /** Its order is the user's own. */
    val editable: Boolean get() = source is Source.List && !offline
    val seconds: Double get() = rows.sumOf { it.item.track.seconds ?: 0.0 }

    fun refresh(force: Boolean = false) {
        if (!force && rows.isNotEmpty() && System.currentTimeMillis() - loadedAt < FRESH_MS) return
        job?.cancel()
        job = model.scope.launch { load(0) }
    }

    fun sort(by: Sort) { sort = by; rows = emptyList(); refresh(force = true) }

    fun loadMore() {
        if (loading || !more) return
        job = model.scope.launch { load(rows.size) }
    }

    private suspend fun load(offset: Int) {
        loading = true
        try {
            val page = page(offset)
            offline = page == null
            if (page == null) {
                if (offset == 0) { rows = local(); total = rows.size }
            } else {
                rows = if (offset == 0) page.first else rows + page.first
                total = page.second
                loadedAt = System.currentTimeMillis()
            }
        } finally { loading = false }
    }

    private suspend fun page(offset: Int): Pair<List<PlaylistEntry>, Int>? {
        val lib = model.app.library
        fun LibraryPage.rows() = items.mapIndexed { i, e -> PlaylistEntry("${offset + i}", e) } to total
        return when (val s = source) {
            is Source.List -> lib.playlist(s.id)?.let { it.entries to it.entries.size }
            is Source.Album -> lib.group("album", s.id, offset)?.rows()
            is Source.Artist -> lib.group("artist", s.title.lowercase(), offset)?.rows()
            is Source.Show -> lib.group("show", s.title.lowercase(), offset)?.rows()
            is Source.Folder -> lib.items(collection = s.title, offset = offset, limit = PAGE)?.rows()
            is Source.Shelf -> lib.shelf(s.id, sort.wire, offset)?.rows()
            Source.Downloaded -> local().let { it to it.size }
        }
    }

    /** What the downloads have of it. */
    private fun local(): List<PlaylistEntry> {
        val ids = (source as? Source.List)?.let { s -> model.playlists.firstOrNull { it.id == s.id }?.itemIds }
        val saved = model.app.downloads.items.value.values
        val mine = if (ids != null) ids.mapNotNull { id -> saved.firstOrNull { it.track.itemId == id } } else saved.filter { source.has(it.track) }
        val sorted = if (ids != null) mine else when (sort) {
            Sort.SAVED, Sort.PLAYED -> mine.sortedByDescending { it.atMs }
            Sort.TITLE -> mine.sortedBy { it.track.title.lowercase() }
            Sort.ARTIST -> mine.sortedBy { it.track.artist.lowercase() + it.track.album.lowercase() }
        }
        return sorted.map { PlaylistEntry(it.track.itemId, LibraryEntry(it.track, ready = it.done, positionS = it.track.startS)) }
    }

    /** Every row, not only those on the screen: for "play all". */
    suspend fun all(): List<LibraryEntry> {
        job?.join()
        while (more && rows.size < MAX_QUEUE) { val had = rows.size; load(had); if (rows.size == had) break }
        return rows.map { it.item }.take(MAX_QUEUE)
    }

    fun show(p: Playlist) { rows = p.entries; total = p.entries.size; loadedAt = System.currentTimeMillis() }

    private companion object {
        const val PAGE = 100
        const val MAX_QUEUE = 500
        const val FRESH_MS = 60_000L
    }
}

/** What the player's pages know and do. Lives as long as the main screen. */
class PlayerModel(val app: AppContainer, val scope: CoroutineScope) {
    private val prefs = app.getSharedPreferences("player_ui", Context.MODE_PRIVATE)

    var overview by mutableStateOf<LibraryOverview?>(null)
        private set
    var episodes by mutableStateOf<List<LibraryEntry>>(emptyList())
        private set
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    /** by → albums, artists, shows. */
    val groups = mutableStateMapOf<String, List<LibraryGroup>>()
    var loading by mutableStateOf(false)
        private set
    /** pawn-server answers, but knows nothing of albums and playlists yet. */
    var outdated by mutableStateOf(false)
        private set
    /** The last look at the library found no server. */
    var offline by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set
    private var noticeJob: Job? = null
    private var loadedAt = 0L
    private val listings = LinkedHashMap<String, Listing>()

    var grid by mutableStateOf(prefs.getBoolean(KEY_GRID, true))
        private set
    var searches by mutableStateOf(prefs.getString(KEY_SEARCHES, "").orEmpty().lines().filter { it.isNotBlank() })
        private set

    val linked: Boolean get() = app.library.linked()

    fun useGrid(on: Boolean) { grid = on; prefs.edit().putBoolean(KEY_GRID, on).apply() }

    fun refresh(force: Boolean = false) {
        if (!linked || loading || !force && overview != null && System.currentTimeMillis() - loadedAt < FRESH_MS) return
        loading = true
        scope.launch {
            try {
                val got = app.library.overview()
                offline = got == null
                if (got != null) {
                    overview = got
                    loadedAt = System.currentTimeMillis()
                    playlists = app.library.playlists() ?: got.playlists
                    episodes = app.library.shelf("podcasts", "saved", limit = 12)?.items.orEmpty()
                    for (by in listOf("album", "artist", "show")) app.library.groups(by)?.let { groups[by] = it }
                    outdated = groups.isEmpty()
                }
            } finally { loading = false }
        }
    }

    fun listing(source: Source): Listing = listings.getOrPut(source.key) { Listing(source, this) }

    fun say(text: String, action: String = "", fault: Boolean = false, act: (() -> Unit)? = null) {
        if (text.isBlank()) return
        noticeJob?.cancel()
        notice = Notice(text, action, fault, act)
        noticeJob = scope.launch { delay(if (act == null) 3500 else 6000); notice = null }
    }

    fun clearNotice() { noticeJob?.cancel(); notice = null }

    /** Do something that needs the server; say so when it cannot be done. */
    private fun ask(block: suspend () -> Unit) {
        scope.launch {
            try { block() } catch (e: IOException) { say("could not reach Pawn: nothing was changed", fault = true) }
        }
    }

    // ── playing ──

    /** Play [source] from the row [index], or all of it. */
    fun play(source: Source, index: Int = 0, shuffle: Boolean = false) {
        scope.launch { start(listing(source).all(), index, shuffle) }
    }

    fun play(entries: List<LibraryEntry>, index: Int = 0) { scope.launch { start(entries, index, shuffle = false) } }

    private suspend fun start(entries: List<LibraryEntry>, index: Int, shuffle: Boolean) {
        val wanted = entries.getOrNull(index)
        val ready = entries.filter { it.ready }
        if (wanted != null && !wanted.ready && !shuffle) { narrate(listOf(wanted)); return }
        if (ready.isEmpty()) { narrate(entries); return }
        val at = if (shuffle) ready.indices.random() else ready.indexOf(wanted).coerceAtLeast(0)
        app.playback.playFrom(ready.map { it.track }, at, shuffle = if (shuffle) true else null)
    }

    /** Articles nobody has read aloud yet: ask for it, they start when done. */
    private suspend fun narrate(entries: List<LibraryEntry>) {
        val waiting = entries.filterNot { it.ready }
        if (waiting.isEmpty()) { say("nothing to play here yet"); return }
        val (_, pending) = app.library.tracksFor(waiting.take(5), app.language.state.value.current)
        if (pending > 0) say("being read aloud: it starts when ready") else say("no audio for this one", fault = true)
    }

    fun enqueue(entries: List<LibraryEntry>, next: Boolean) {
        scope.launch {
            val ready = entries.filter { it.ready }.map { it.track }
            if (ready.isEmpty()) { narrate(entries); return@launch }
            val idle = app.playback.deck.value.queue.empty
            app.playback.enqueue(ready, next)
            val what = if (ready.size == 1) ready[0].name else "${ready.size} tracks"
            say(if (idle) "queued: $what" else if (next) "up next: $what" else "added to the queue: $what")
        }
    }

    /** Change the queue, and offer to change it back. */
    fun queueEdit(text: String, edit: suspend () -> Unit) {
        val before = app.playback.deck.value.queue
        scope.launch {
            edit()
            say(text, "undo") { scope.launch { app.playback.restore(before) } }
        }
    }

    // ── likes, playlists, downloads ──

    fun like(itemId: String, on: Boolean) {
        scope.launch { app.likes.set(itemId, on); listings.values.forEach { if ((it.source as? Source.List)?.liked == true) it.refresh(force = true) } }
        say(if (on) "added to Liked" else "removed from Liked")
    }

    private fun put(p: Playlist?) {
        p ?: return
        playlists = if (playlists.any { it.id == p.id }) playlists.map { if (it.id == p.id) p else it } else playlists + p
        listings["playlist:${p.id}"]?.show(p)
    }

    fun createPlaylist(name: String, itemIds: List<String> = emptyList(), done: (Playlist) -> Unit = {}) = ask {
        val made = app.library.createPlaylist(name.trim(), itemIds.distinct()) ?: return@ask
        put(made)
        say("made \"${made.name}\"" + if (itemIds.isEmpty()) "" else " with ${itemIds.size} tracks")
        done(made)
    }

    fun addToPlaylist(p: Playlist, itemIds: List<String>) = ask {
        put(app.library.addToPlaylist(p.id, itemIds))
        say("added to \"${p.name}\"")
    }

    fun renamePlaylist(id: String, name: String) = ask { put(app.library.renamePlaylist(id, name.trim())) }

    fun deletePlaylist(id: String, done: () -> Unit) = ask {
        app.library.deletePlaylist(id)
        val name = playlists.firstOrNull { it.id == id }?.name.orEmpty()
        playlists = playlists.filterNot { it.id == id }
        listings.remove("playlist:$id")
        say("deleted \"$name\"")
        done()
    }

    fun removeFromPlaylist(id: String, row: PlaylistEntry) {
        val list = listings["playlist:$id"]
        list?.let { it.rows -= row }
        ask { put(app.library.removeFromPlaylist(id, listOf(row.entryId))); say("removed \"${row.item.track.name}\"") }
    }

    /** The row [entryId] was dropped after [after] ("" = first); the page shows it already. */
    fun moveInPlaylist(id: String, entryId: String, after: String) = ask {
        try {
            put(app.library.moveInPlaylist(id, entryId, after))
        } catch (e: IOException) {
            listings["playlist:$id"]?.refresh(force = true)
            throw e
        }
    }

    fun download(entries: List<LibraryEntry>) {
        val ready = entries.filter { it.ready }.map { it.track }.filterNot { app.downloads.has(it.itemId) }
        if (ready.isEmpty()) { say("already on this phone"); return }
        app.downloads.add(ready)
        say("downloading ${if (ready.size == 1) ready[0].name else "${ready.size} tracks"}" + if (app.playbackSettings.current.downloadOnWifiOnly) " (on Wi-Fi)" else "")
    }

    fun download(source: Source) { scope.launch { download(listing(source).all()) } }

    fun removeDownloads(tracks: List<Track>) {
        app.downloads.remove(tracks.map { it.itemId })
        say("removed from this phone", "undo") { app.downloads.add(tracks) }
        listings["downloads"]?.refresh(force = true)
    }

    // ── search ──

    fun remember(search: String) {
        val s = search.trim()
        if (s.length < 2) return
        keep((listOf(s) + searches.filterNot { it.equals(s, true) }).take(10))
    }

    fun forget(search: String) = keep(searches - search)

    private fun keep(list: List<String>) { searches = list; prefs.edit().putString(KEY_SEARCHES, list.joinToString("\n")).apply() }

    private companion object {
        const val FRESH_MS = 2 * 60_000L
        const val KEY_GRID = "grid"
        const val KEY_SEARCHES = "searches"
    }
}
