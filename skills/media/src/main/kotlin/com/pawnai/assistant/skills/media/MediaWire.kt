package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.Chapter
import com.pawnai.assistant.sdk.LibraryCollection
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.LibraryGroup
import com.pawnai.assistant.sdk.LibraryOverview
import com.pawnai.assistant.sdk.LibraryPage
import com.pawnai.assistant.sdk.LibraryShelf
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.Playlist
import com.pawnai.assistant.sdk.PlaylistEntry
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.num
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.sdk.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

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

    /** Null without a URL: nothing to play yet. */
    fun track(o: JsonObject, absolute: (String) -> String): Track? =
        o.str("url")?.takeIf { it.isNotBlank() }?.let { details(o, absolute).copy(url = absolute(it)) }

    private fun details(o: JsonObject, absolute: (String) -> String) = Track(
        itemId = o.str("item_id") ?: o.str("id").orEmpty(),
        title = o.str("title").orEmpty(),
        url = "",
        kind = o.str("kind") ?: "article",
        collection = o.str("collection").orEmpty(),
        artist = o.str("artist").orEmpty(),
        seconds = o.num("seconds"),
        startS = o.num("start_s") ?: 0.0,
        album = o.str("album").orEmpty(),
        podcast = o.str("podcast").orEmpty(),
        coverUrl = cover(o, absolute),
        chapters = o.list("chapters").map { Chapter(it.num("start_s") ?: 0.0, it.str("title").orEmpty()) },
    )

    private fun cover(o: JsonObject, absolute: (String) -> String) = o.str("cover_url")?.takeIf { it.isNotBlank() }?.let(absolute).orEmpty()

    /** `GET …/media/library` → playlists, collections, shelves, resume. */
    fun overview(o: JsonObject, absolute: (String) -> String): LibraryOverview = LibraryOverview(
        collections = o.list("collections").mapNotNull { c ->
            val name = c.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            LibraryCollection(name, c.str("color").orEmpty(), c.int("count") ?: 0, c.num("seconds") ?: 0.0, cover(c, absolute))
        },
        shelves = o.obj("shelves").orEmpty().mapNotNull { (id, v) ->
            (v as? JsonObject)?.let { LibraryShelf(id, it.int("count") ?: 0, it.num("seconds") ?: 0.0) }
        },
        resume = entries(o["resume"], absolute),
        playlists = playlists(o, absolute),
    )

    /** `GET …/media/items` → one page of entries. */
    fun page(o: JsonObject, absolute: (String) -> String): LibraryPage {
        val items = entries(o["items"], absolute)
        return LibraryPage(items, o.int("total") ?: items.size)
    }

    /** `GET …/media/groups` → albums, artists or shows. */
    fun groups(o: JsonObject, absolute: (String) -> String): List<LibraryGroup> = o.list("groups").mapNotNull { g ->
        LibraryGroup(
            g.str("id") ?: return@mapNotNull null, g.str("name").orEmpty(), g.str("sub").orEmpty(),
            g.int("count") ?: 0, g.num("seconds") ?: 0.0, cover(g, absolute),
        )
    }

    fun playlists(o: JsonObject, absolute: (String) -> String): List<Playlist> = o.list("playlists").mapNotNull { playlist(it, absolute) }

    fun playlist(o: JsonObject, absolute: (String) -> String): Playlist? = Playlist(
        id = o.str("id") ?: return null,
        name = o.str("name").orEmpty(),
        color = o.str("color").orEmpty(),
        count = o.int("count") ?: 0,
        seconds = o.num("seconds") ?: 0.0,
        coverUrl = cover(o, absolute),
        liked = o.bool("liked") ?: (o.str("name").equals("liked", ignoreCase = true)),
        itemIds = o.strings("item_ids"),
        entries = o.list("entries").mapNotNull { e -> entry(e, absolute)?.let { PlaylistEntry(e.str("entry_id").orEmpty(), it) } },
    )

    fun entries(json: JsonElement?, absolute: (String) -> String): List<LibraryEntry> =
        (json as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { e -> entry(e, absolute) } }

    /** A browse entry; one not [LibraryEntry.ready] has no URL (`Track.url` is empty). */
    fun entry(o: JsonObject, absolute: (String) -> String): LibraryEntry? {
        if (o.str("item_id") == null && o.str("id") == null) return null
        val url = o.str("url").orEmpty()
        val ready = url.isNotBlank() && o.bool("ready") ?: true
        return LibraryEntry(
            track = details(o, absolute).copy(url = if (ready) absolute(url) else ""),
            ready = ready,
            positionS = o.num("position_s") ?: 0.0,
            playedAt = o.str("played_at").orEmpty(),
            savedAt = o.str("saved_at").orEmpty(),
            narrationStatus = o.str("narration_status").orEmpty(),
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
}
