package com.pawnai.assistant.playback

import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.LibraryOverview
import com.pawnai.assistant.sdk.LibraryPage
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.skills.media.MediaWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** pawn-server's library through the phone-bridge registration (the device token). */
class AndroidMediaLibrary(private val app: AppContainer) : MediaLibrary {
    override fun linked() = app.bridgeSettings.current.registered && app.bridgeClient.configured

    override suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved = withContext(Dispatchers.IO) {
        val s = app.bridgeSettings.current
        val body = JsonObject(target.mapValues { (_, v) -> if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString()) })
        val o = app.bridgeClient.mediaResolve(s.deviceId, app.bridgeSettings.deviceToken, body, lang.code)
        MediaWire.resolved(o, app.bridgeClient::mediaUrl).also { if (it.pending && it.queue.isEmpty()) awaitNarration(target["item_id"]?.toString()) }
    }

    override suspend fun overview(): LibraryOverview? = browse("overview") {
        MediaWire.overview(app.bridgeClient.mediaLibrary(it, app.bridgeSettings.deviceToken), app.bridgeClient::mediaUrl)
    }

    override suspend fun items(collection: String, shelf: String, query: String, offset: Int, limit: Int): LibraryPage? = browse("items") {
        val o = app.bridgeClient.mediaItems(it, app.bridgeSettings.deviceToken, collection, shelf, query, offset, limit)
        MediaWire.page(o, app.bridgeClient::mediaUrl)
    }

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

    private suspend fun <T> browse(what: String, block: (String) -> T): T? {
        if (!linked()) return null
        return withContext(Dispatchers.IO) {
            runCatching { block(app.bridgeSettings.current.deviceId) }
                .onFailure { Log.w(TAG, "library $what: ${it.message}") }
                .getOrNull()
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
        const val POLL_MS = 10_000L
        const val POLL_FOR_MS = 5 * 60_000L
    }
}
