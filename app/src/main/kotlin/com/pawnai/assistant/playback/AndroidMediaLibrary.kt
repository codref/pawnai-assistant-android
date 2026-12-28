package com.pawnai.assistant.playback

import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.LibraryGroup
import com.pawnai.assistant.sdk.LibraryOverview
import com.pawnai.assistant.sdk.LibraryPage
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.Playlist
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.skills.media.MediaWire
import com.pawnai.assistant.skills.media.Spoken
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** pawn-server's library through the phone-bridge registration (the device token). */
class AndroidMediaLibrary(private val app: AppContainer) : MediaLibrary {
    private val device get() = app.device

    override fun linked() = device.linked

    override suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved {
        val o = device.post("/media/resolve", buildJsonObject {
            put("target", JsonObject(target.mapValues { (_, v) -> if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString()) }))
            put("lang", lang.code)
            put("narrate", true)
            put("share", false) // the player puts it in the shared queue itself
        })
        return MediaWire.resolved(o, device::absolute).also { if (it.pending && it.queue.isEmpty()) awaitNarration(target["item_id"]?.toString()) }
    }

    override suspend fun overview(): LibraryOverview? = browse("overview") { MediaWire.overview(device.get("/media/library"), device::absolute) }

    override suspend fun items(collection: String, shelf: String, query: String, offset: Int, limit: Int): LibraryPage? =
        page("collection" to collection, "shelf" to shelf, "q" to query, "offset" to offset, "limit" to limit)

    /** One album, artist or show ([by] = album, artist, show; [group] = [LibraryGroup.id]). */
    suspend fun group(by: String, group: String, offset: Int = 0, limit: Int = PAGE): LibraryPage? =
        page("by" to by, "group" to group, "offset" to offset, "limit" to limit)

    /** A shelf in the order the user chose (saved, title, artist, played). */
    suspend fun shelf(shelf: String, sort: String, offset: Int = 0, limit: Int = PAGE): LibraryPage? =
        page("shelf" to shelf, "sort" to sort, "offset" to offset, "limit" to limit)

    private suspend fun page(vararg query: Pair<String, Any?>): LibraryPage? = browse("items") {
        MediaWire.page(device.get("/media/items" + PawnHttp.query(*query)), device::absolute)
    }

    suspend fun groups(by: String): List<LibraryGroup>? = browse("groups") {
        MediaWire.groups(device.get("/media/groups" + PawnHttp.query("by" to by)), device::absolute)
    }

    override suspend fun episodes(show: String): List<Track> {
        val known = groups("show").orEmpty()
        val at = Spoken.closest(show, known.map { it.name }) ?: return emptyList()
        return group("show", known[at].id)?.items.orEmpty().filter { it.ready }.map { it.track }
    }

    override suspend fun addTo(playlist: String, itemId: String): String? {
        val known = MediaWire.playlists(device.get("/media/playlists"), device::absolute)
        val at = Spoken.closest(playlist, known.map { it.name }) ?: return null
        addToPlaylist(known[at].id, listOf(itemId))
        return known[at].name
    }

    // ── playlists: a failure is thrown, so the screen can say that nothing was changed ──

    suspend fun playlists(): List<Playlist>? = browse("playlists") { MediaWire.playlists(device.get("/media/playlists"), device::absolute) }
    suspend fun playlist(id: String): Playlist? = browse("playlist") { MediaWire.playlist(device.get(path(id)), device::absolute) }

    suspend fun createPlaylist(name: String, itemIds: List<String> = emptyList()): Playlist? =
        MediaWire.playlist(device.post("/media/playlists", buildJsonObject { put("name", name); put("item_ids", ids(itemIds)) }), device::absolute)

    suspend fun renamePlaylist(id: String, name: String): Playlist? =
        MediaWire.playlist(device.call("PATCH", path(id), buildJsonObject { put("name", name) }), device::absolute)

    suspend fun deletePlaylist(id: String) { device.call("DELETE", path(id)) }

    suspend fun addToPlaylist(id: String, itemIds: List<String>): Playlist? =
        MediaWire.playlist(device.post(path(id) + "/entries", buildJsonObject { put("item_ids", ids(itemIds)) }), device::absolute)

    suspend fun removeFromPlaylist(id: String, entryIds: List<String>): Playlist? =
        MediaWire.playlist(device.post(path(id) + "/entries/remove", buildJsonObject { put("entry_ids", ids(entryIds)) }), device::absolute)

    /** Put [entryId] after the entry [after]; "" = first. */
    suspend fun moveInPlaylist(id: String, entryId: String, after: String): Playlist? =
        MediaWire.playlist(device.call("PATCH", path(id) + "/entries/" + PawnHttp.enc(entryId), buildJsonObject { put("after", after) }), device::absolute)

    private fun path(id: String) = "/media/playlists/" + PawnHttp.enc(id)
    private fun ids(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

    /**
     * The tracks to queue for [entries]: ready ones as they are; the rest are articles not narrated
     * yet, asked of `media/resolve` one by one (the server narrates them and sends `media_play` when
     * done). Returns the playable tracks and how many are on their way.
     */
    suspend fun tracksFor(entries: List<LibraryEntry>, lang: Lang): Pair<List<Track>, Int> {
        val ready = entries.filter { it.ready }.map { it.track }
        var pending = 0
        for (e in entries.filterNot { it.ready }) {
            runCatching { resolve(mapOf("item_id" to e.track.itemId), lang) }
                .onSuccess { r -> if (r.queue.isEmpty() && r.pending) pending++ }
                .onFailure { Log.w(TAG, "narrate ${e.track.itemId}: ${it.message}") }
        }
        return ready to pending
    }

    /** Null when unlinked or unreachable. */
    private suspend fun <T> browse(what: String, ask: suspend () -> T): T? {
        if (!linked()) return null
        return try {
            ask()
        } catch (e: IOException) {
            Log.w(TAG, "library $what: ${e.message}")
            null
        }
    }

    /**
     * A narration is being made: pawn-server sends `media_play` when it is ready, waking the phone by
     * push. The push may never arrive (battery savers), so ask for it every [POLL_MS] for a while,
     * until [itemId] is queued (or, for a broad request, until anything plays).
     */
    private fun awaitNarration(itemId: String?) {
        poll?.cancel()
        poll = app.scope.launch(Dispatchers.IO) {
            val until = System.currentTimeMillis() + POLL_FOR_MS
            while (System.currentTimeMillis() < until) {
                delay(POLL_MS)
                runCatching { app.bridge.drainCommands() }
                val st = app.playback.state.value
                if (itemId == null && st.source == PlaybackSource.MEDIA) break
                if (itemId != null && st.queue.any { it.itemId == itemId }) break
            }
        }
    }

    private companion object {
        const val TAG = "PawnLibrary"
        @Volatile var poll: Job? = null
        const val PAGE = 100
        const val POLL_MS = 10_000L
        const val POLL_FOR_MS = 5 * 60_000L
    }
}
