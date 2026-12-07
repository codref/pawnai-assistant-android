package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * pawn-server's media JSON (pawnai docs/LIBRARY.md): the `/media/resolve` reply and the queue of a
 * `media_play` command. Server-relative `/v1/media/…` URLs become absolute with [absolute].
 */
object MediaWire {
    fun resolved(o: JsonObject, absolute: (String) -> String): MediaResolved = MediaResolved(
        say = o.str("say").orEmpty(),
        queue = queue(o["queue"], absolute),
        pending = when (val p = o["pending"]) {
            is JsonArray -> p.isNotEmpty()
            is JsonPrimitive -> p.booleanOrNull ?: false
            else -> false
        },
    )

    /** Tracks with a URL, in order; anything malformed is skipped. */
    fun queue(json: JsonElement?, absolute: (String) -> String): List<Track> =
        (json as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { t -> track(t, absolute) } }

    fun track(o: JsonObject, absolute: (String) -> String): Track? {
        val url = o.str("url")?.takeIf { it.isNotBlank() } ?: return null
        return Track(
            itemId = o.str("item_id") ?: o.str("id").orEmpty(),
            title = o.str("title").orEmpty(),
            url = absolute(url),
            kind = o.str("kind") ?: "article",
            collection = o.str("collection").orEmpty(),
            artist = o.str("artist").orEmpty(),
            seconds = o.num("seconds"),
            startS = o.num("start_s") ?: 0.0,
        )
    }

    /** A `media_control` seek argument: `"+30"` / `"-15"` → relative (true), `"90"` → absolute. Null if not a number. */
    fun seek(raw: String): Pair<Double, Boolean>? {
        val text = raw.trim()
        val value = text.toDoubleOrNull() ?: return null
        return value to (text.startsWith("+") || text.startsWith("-"))
    }

    /** `/v1/media/x` on [server] → `https://server/v1/media/x`; absolute URLs are kept. */
    fun join(server: String, url: String): String =
        if (url.startsWith("/")) server.trimEnd('/') + url else url

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.doubleOrNull
}
