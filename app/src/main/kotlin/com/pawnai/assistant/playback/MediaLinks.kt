package com.pawnai.assistant.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.pawnai.assistant.bridge.DeviceSession
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.skills.media.MediaWire
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Signed links to library audio. They last hours, a queue lasts days: the player holds
 * `pawn://item/{id}` and the link is looked up when the sound is really needed.
 */
class MediaLinks(private val device: DeviceSession) {
    private data class Link(val url: String, val until: Long)
    private val links = ConcurrentHashMap<String, Link>()

    /** Remember a link that came with a list. */
    fun offer(itemId: String, url: String) {
        if (itemId.isEmpty() || url.isBlank()) return
        val until = runCatching { Uri.parse(url).getQueryParameter("exp")?.toLong() }.getOrNull()?.times(1000) ?: (System.currentTimeMillis() + UNKNOWN_MS)
        links[itemId] = Link(url, until)
    }

    fun offer(tracks: List<Track>) = tracks.forEach { offer(it.itemId, it.url) }

    fun forget(itemId: String) { links.remove(itemId) }

    /** A link good for now; asks the server when the known one is old. Blocking (the player's loading thread). */
    fun url(itemId: String): String {
        links[itemId]?.let { if (it.until > System.currentTimeMillis() + MARGIN_MS) return it.url }
        if (!device.linked) throw IOException("not linked to Pawn")
        for (t in sign(listOf(itemId))) offer(t.itemId, t.url)
        return links[itemId]?.url ?: throw IOException("no audio for $itemId")
    }

    /** Fresh entries for [ids]; unknown ones are left out. */
    fun sign(ids: List<String>): List<Track> = try {
        val o = device.blocking("POST", "/media/sign", buildJsonObject { put("item_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } }) })
        MediaWire.entries(o["tracks"], device::absolute).map { it.track }
    } catch (e: PhoneBridgeException) {
        // A server from before /media/sign: it signs as part of an answer to "play this".
        if (e.code != 404 && e.code != 405) throw e
        Log.i(TAG, "no media/sign on this server")
        ids.mapNotNull { id ->
            val o = device.blocking("POST", "/media/resolve", buildJsonObject {
                put("target", buildJsonObject { put("item_id", id) }); put("lang", "en"); put("narrate", false); put("share", false)
            })
            MediaWire.resolved(o, device::absolute).queue.firstOrNull()
        }
    }

    companion object {
        private const val TAG = "PawnLinks"
        private const val MARGIN_MS = 60_000L
        private const val UNKNOWN_MS = 3_600_000L
        const val SCHEME = "pawn"

        /** What the player and the caches know an item as. */
        fun uri(itemId: String): Uri = Uri.Builder().scheme(SCHEME).authority("item").appendPath(itemId).build()
        fun itemId(uri: Uri): String = uri.lastPathSegment.orEmpty()
    }
}

/** `pawn://item/{id}` over HTTP, signing again once when the server says the link is no longer good. */
@OptIn(UnstableApi::class)
class LinkDataSource(private val http: HttpDataSource, private val links: MediaLinks) : DataSource {
    private var asked: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        val id = MediaLinks.itemId(dataSpec.uri)
        asked = dataSpec.uri
        return try {
            http.open(dataSpec.withUri(Uri.parse(links.url(id))))
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode !in setOf(401, 403, 410)) throw e
            http.close()
            links.forget(id)
            http.open(dataSpec.withUri(Uri.parse(links.url(id))))
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = http.read(buffer, offset, length)
    /** Ours, not the signed one: the cache would keep that and use it when it has expired. */
    override fun getUri(): Uri? = asked
    override fun getResponseHeaders(): Map<String, List<String>> = http.responseHeaders
    override fun addTransferListener(transferListener: TransferListener) = http.addTransferListener(transferListener)
    override fun close() { asked = null; http.close() }

    class Factory(private val http: HttpDataSource.Factory, private val links: MediaLinks) : DataSource.Factory {
        override fun createDataSource(): DataSource = LinkDataSource(http.createDataSource(), links)
    }
}

/** Library items through the caches, everything else (radio) straight from the network. */
@OptIn(UnstableApi::class)
class SourceByScheme(private val library: DataSource, private val other: DataSource) : DataSource {
    private var used: DataSource? = null

    override fun open(dataSpec: DataSpec): Long {
        val source = if (dataSpec.uri.scheme == MediaLinks.SCHEME) library else other
        used = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(used).read(buffer, offset, length)
    override fun getUri(): Uri? = used?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = used?.responseHeaders.orEmpty()
    override fun addTransferListener(transferListener: TransferListener) { library.addTransferListener(transferListener); other.addTransferListener(transferListener) }
    override fun close() { used?.close(); used = null }
}
