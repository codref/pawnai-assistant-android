package com.pawnai.assistant.player

import com.pawnai.assistant.sdk.Chapter
import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.num
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.sdk.strings
import com.pawnai.assistant.sdk.tidyTitle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One place in the queue. The same item may be queued twice: [key] tells them apart. */
data class QueueEntry(
    val key: String,
    val itemId: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val collection: String = "",
    /** `article` (narration) or `audio` (music, podcast). */
    val kind: String = "audio",
    val podcast: Boolean = false,
    val chapters: List<Chapter> = emptyList(),
    val seconds: Double? = null,
    /** False while an article has no narration yet: it is skipped. */
    val audio: Boolean = true,
    /** Where the user stopped last time. */
    val resumeS: Double = 0.0,
    val coverUrl: String = "",
) {
    /** Podcasts and narrations continue where they stopped; music starts from the top. */
    val resumes: Boolean get() = kind != "audio" || podcast
    val music: Boolean get() = !resumes
    /** [title] as the user should see it. */
    val name: String get() = if (music) tidyTitle(title) else title
    /** What a drawn cover is worked out from: the same as in the portal. */
    val coverSeed: String get() = "${album.ifEmpty { title }}|$artist"

    fun track(url: String = "") = Track(
        itemId = itemId, title = title, url = url, kind = kind, collection = collection, artist = artist, seconds = seconds,
        startS = if (resumes) resumeS else 0.0, album = album, podcast = if (podcast) artist.ifEmpty { collection } else "",
        coverUrl = coverUrl, chapters = chapters,
    )

    companion object {
        /** A queue place for [track], under a [key] of our own until the server gives it one. */
        fun of(track: Track, key: String) = QueueEntry(
            key = key, itemId = track.itemId, title = track.title, artist = track.artist, album = track.album, collection = track.collection,
            kind = track.kind, podcast = track.podcast.isNotEmpty(), chapters = track.chapters, seconds = track.seconds,
            resumeS = track.startS, coverUrl = track.coverUrl,
        )
    }
}

/** Who makes the sound: a browser tab, a computer, or a phone (`device:{id}`). */
data class Holder(val id: String, val name: String)

/** The play queue the user's devices share (pawnai docs/LIBRARY.md#player), or this phone's own when offline. */
data class QueueState(
    val rev: Int = 0,
    /** Grows with every transport command; how a device tells an order from a report. */
    val commandSeq: Int = 0,
    val changedBy: String = "",
    val entries: List<QueueEntry> = emptyList(),
    val currentKey: String = "",
    val positionS: Double = 0.0,
    val playing: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val holder: Holder? = null,
    /** The order before shuffling, when the shuffle was made here. */
    val original: List<String> = emptyList(),
) {
    val index: Int get() = entries.indexOfFirst { it.key == currentKey }
    val current: QueueEntry? get() = entries.firstOrNull { it.key == currentKey }
    val empty: Boolean get() = entries.isEmpty()
    fun entry(key: String): QueueEntry? = entries.firstOrNull { it.key == key }
    fun heldBy(client: String): Boolean = holder?.id == client
}

/** Contract `contracts/voice/player_state.json`, and this phone's own file (the same shape). */
object QueueWire {
    fun state(o: JsonObject): QueueState = QueueState(
        rev = o.int("rev") ?: 0,
        commandSeq = o.int("command_seq") ?: 0,
        changedBy = o.str("changed_by").orEmpty(),
        entries = o.list("entries").mapNotNull(::entry),
        currentKey = o.str("current_key").orEmpty(),
        positionS = o.num("position_s") ?: 0.0,
        playing = o.str("state") == "playing",
        shuffle = o.bool("shuffle") ?: false,
        repeat = RepeatMode.of(o.str("repeat")),
        holder = o.obj("holder")?.let { h -> h.str("id")?.let { Holder(it, h.str("name").orEmpty()) } },
        original = o.strings("original"),
    )

    fun entry(o: JsonObject): QueueEntry? {
        return QueueEntry(
            key = o.str("key") ?: return null,
            itemId = o.str("item_id") ?: return null,
            title = o.str("title").orEmpty(),
            artist = o.str("artist").orEmpty(),
            album = o.str("album").orEmpty(),
            collection = o.str("collection").orEmpty(),
            kind = o.str("kind") ?: "article",
            podcast = o.bool("podcast") ?: false,
            chapters = o.list("chapters").map { Chapter(it.num("start_s") ?: 0.0, it.str("title").orEmpty()) },
            seconds = o.num("seconds"),
            audio = o.bool("audio") ?: true,
            resumeS = o.num("resume_s") ?: 0.0,
            coverUrl = o.str("cover_url").orEmpty(),
        )
    }

    fun json(s: QueueState): JsonObject = buildJsonObject {
        put("rev", s.rev)
        put("command_seq", s.commandSeq)
        put("changed_by", s.changedBy)
        put("entries", buildJsonArray { s.entries.forEach { add(json(it)) } })
        put("current_key", s.currentKey)
        put("position_s", s.positionS)
        put("state", if (s.playing) "playing" else "paused")
        put("shuffle", s.shuffle)
        put("repeat", s.repeat.wire)
        s.holder?.let { h -> put("holder", buildJsonObject { put("id", h.id); put("name", h.name) }) }
        if (s.original.isNotEmpty()) put("original", JsonArray(s.original.map(::JsonPrimitive)))
    }

    fun json(e: QueueEntry): JsonObject = buildJsonObject {
        put("key", e.key)
        put("item_id", e.itemId)
        put("title", e.title)
        put("artist", e.artist)
        put("album", e.album)
        put("collection", e.collection)
        put("kind", e.kind)
        put("podcast", e.podcast)
        if (e.chapters.isNotEmpty()) {
            put("chapters", buildJsonArray { e.chapters.forEach { c -> add(buildJsonObject { put("start_s", c.startS); put("title", c.title) }) } })
        }
        e.seconds?.let { put("seconds", it) }
        put("audio", e.audio)
        put("resume_s", e.resumeS)
        put("cover_url", e.coverUrl)
    }
}
