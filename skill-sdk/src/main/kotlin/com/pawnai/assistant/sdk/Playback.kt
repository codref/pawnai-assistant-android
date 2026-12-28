package com.pawnai.assistant.sdk

import kotlinx.coroutines.flow.StateFlow

/** One playable item of the user's Pawn library (`/media/resolve` queue entry). */
data class Track(
    val itemId: String,
    val title: String,
    /** Absolute stream URL (signed, no auth header needed). */
    val url: String,
    /** `article` (narration) or `audio` (music, podcast). */
    val kind: String = "article",
    val collection: String = "",
    val artist: String = "",
    val seconds: Double? = null,
    /** Resume point in seconds (narrations remember where you stopped). */
    val startS: Double = 0.0,
    val album: String = "",
    /** The show, for a podcast episode; empty for everything else. */
    val podcast: String = "",
    /** Signed link to the artwork; empty = none (the app draws one). */
    val coverUrl: String = "",
    val chapters: List<Chapter> = emptyList(),
)

/**
 * A title fit to be read, on the screen or aloud: files uploaded without tags are called
 * "04 - 99-Days-In-The-Rain".
 */
fun tidyTitle(title: String): String {
    val bare = LEADING_NUMBER.replace(title.trim(), "").trim()
    if (bare.isEmpty()) return title
    val glued = ' ' !in bare && bare.count { it == '-' || it == '_' } >= 1 && bare.any(Char::isLetter)
    return if (glued) bare.replace('_', ' ').replace('-', ' ').trim() else bare
}

private val LEADING_NUMBER = Regex("^\\d{1,3}\\s*(?:[-–—_]|\\.\\s)\\s*(?=\\S)")

/** [Track.title] as the user should see and hear it. */
val Track.name: String get() = if (kind == "audio" && podcast.isEmpty()) tidyTitle(title) else title

data class Chapter(val startS: Double, val title: String)

enum class RepeatMode(val wire: String) {
    OFF("off"), ALL("all"), ONE("one");

    /** The next one a repeat button shows. */
    val next: RepeatMode get() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(wire: String?) = entries.firstOrNull { it.wire == wire } ?: OFF
    }
}

enum class PlaybackSource { NONE, MEDIA, RADIO }

/** What the app's player is doing. One player: library playback and the radio never overlap. */
data class PlaybackState(
    val source: PlaybackSource = PlaybackSource.NONE,
    /** Library: the track title. Radio: the station name. */
    val title: String = "",
    val artist: String = "",
    val collection: String = "",
    /** Radio: the station's TuneIn id. */
    val stationId: String = "",
    /** Radio: the stream's current song (ICY metadata), if any. */
    val nowPlaying: String = "",
    /** 0-based position in the queue, and its length (library). */
    val index: Int = 0,
    val total: Int = 0,
    val paused: Boolean = false,
    val positionS: Double = 0.0,
    val durationS: Double = 0.0,
    val ducked: Boolean = false,
    val error: String = "",
    /** Library: the whole queue, in play order ([index] is the current one). */
    val queue: List<Track> = emptyList(),
    /** Radio: the station's logo URL and slogan. */
    val logo: String = "",
    val subtext: String = "",
    /** Loaded, but held back until the voice session releases the call audio path. */
    val waiting: Boolean = false,
    /** Seconds buffered ahead of the start of the item. */
    val bufferedS: Double = 0.0,
    /** Library: the sound comes from this other device ("Chrome · Linux"); empty = from here. */
    val remote: String = "",
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    /** Playing speed: podcasts and narrations only, music is always 1. */
    val speed: Float = 1f,
) {
    val playing get() = source != PlaybackSource.NONE
    /** Live radio cannot be scrubbed or skipped. */
    val canSeek get() = source == PlaybackSource.MEDIA
    /** Tracks after the current one. */
    val remaining get() = (total - index - 1).coerceAtLeast(0)
}

/** The app's player, as skills see it. Calls may suspend while they hop to the player's thread. */
interface PlaybackControl {
    val state: StateFlow<PlaybackState>

    /** Play [tracks] now ([append] = after the current queue). Stops the radio. */
    suspend fun playQueue(tracks: List<Track>, append: Boolean = false)
    /** Play a live stream; the next URL is tried when one fails. Stops library playback. */
    suspend fun playRadio(stationId: String, name: String, urls: List<String>, nowPlaying: String = "", logo: String = "", subtext: String = "")
    suspend fun pause()
    suspend fun resume()
    /** False when this was the last track (playback stops). */
    suspend fun next(): Boolean
    suspend fun prev()
    /** Jump by [seconds] (negative = back). */
    suspend fun seekBy(seconds: Int)
    /** Jump to [seconds] into the current item. */
    suspend fun seekTo(seconds: Double)
    suspend fun stop()

    /** There is a queue to go on with, even when nothing is loaded ([PlaybackState.playing] is false). */
    val canResume: Boolean get() = state.value.playing
    suspend fun setShuffle(on: Boolean) {}
    suspend fun setRepeat(mode: RepeatMode) {}
    suspend fun setSpeed(speed: Float) {}
    /** Stop by itself in [minutes]; 0 = never mind. */
    suspend fun sleepIn(minutes: Int) {}
    /** Stop by itself at the end of the track, or of its current [chapter]. */
    suspend fun sleepAtEnd(chapter: Boolean = false) {}
    /** Put the current item among the liked ones, or take it out. False when nothing from the library is on. */
    suspend fun like(on: Boolean): Boolean = false
    /** Bring here what another device is playing. False when there is nothing to bring. */
    suspend fun playHere(): Boolean = false

    /** Library queue: play item [index] from its start (or its resume point). */
    suspend fun skipTo(index: Int) {}
    /** Library queue: drop item [index] (the current one moves on to the next). */
    suspend fun removeAt(index: Int) {}
    /** Library queue: move item [from] to position [to]. */
    suspend fun move(from: Int, to: Int) {}

    /**
     * Library: put [tracks] right after the current item (starts them when nothing plays). Players
     * that cannot insert append instead.
     */
    suspend fun playNext(tracks: List<Track>) = playQueue(tracks, append = state.value.source == PlaybackSource.MEDIA)
}

/**
 * pawn-server's library: what to play for a voice command (`media/resolve`) and, read-only, what is
 * there to browse (`media/library`, `media/items`). Curation stays in the Pawn portal.
 */
interface MediaLibrary {
    /** This phone is registered with pawn-server (the library needs the device token). */
    fun linked(): Boolean

    /**
     * What to play for [target] (`{shelf|latest|collection|query|item_id, kind?}`). Throws when the
     * server cannot be reached or rejects the request.
     */
    suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved

    /** The episodes of the podcast the user calls [show], newest first; empty when there is no such show. */
    suspend fun episodes(show: String): List<Track> = emptyList()

    /** Put [itemId] in the playlist the user calls [playlist]: its real name, or null when there is none. Throws when unreachable. */
    suspend fun addTo(playlist: String, itemId: String): String? = null

    /** Collections, shelves and what was left half-way. Null when unlinked or unreachable. */
    suspend fun overview(): LibraryOverview? = null

    /**
     * One page of playable items: a [collection] (track order), a [shelf] (`listen` | `music`), a
     * [query] (keywords, then meaning), or everything with audio. Null when unlinked or unreachable.
     */
    suspend fun items(collection: String = "", shelf: String = "", query: String = "", offset: Int = 0, limit: Int = 50): LibraryPage? = null
}

/** [say] is spoken before the queue starts; [pending] = narrations being made, which arrive later. */
data class MediaResolved(val say: String, val queue: List<Track>, val pending: Boolean)

/**
 * A browsable library item. [ready] = the audio exists and [Track.url] is set; otherwise it is an
 * article not narrated yet, played through [MediaLibrary.resolve] with its `item_id`.
 */
data class LibraryEntry(
    val track: Track,
    val ready: Boolean,
    val positionS: Double = 0.0,
    val playedAt: String = "",
    val savedAt: String = "",
    val narrationStatus: String = "",
)

/** A library collection: a folder of Pawn (an item is in one at most, ordered in the portal). */
data class LibraryCollection(val name: String, val color: String = "", val count: Int = 0, val seconds: Double = 0.0, val coverUrl: String = "")

/** An album, an artist or a podcast show, made up from the items. */
data class LibraryGroup(val id: String, val name: String, val sub: String = "", val count: Int = 0, val seconds: Double = 0.0, val coverUrl: String = "")

data class Playlist(
    val id: String,
    val name: String,
    val color: String = "",
    val count: Int = 0,
    val seconds: Double = 0.0,
    val coverUrl: String = "",
    /** The one the heart button fills. */
    val liked: Boolean = false,
    val itemIds: List<String> = emptyList(),
    /** Only when one playlist was asked for. */
    val entries: List<PlaylistEntry> = emptyList(),
)

/** The same item may be in a playlist twice: [entryId] tells them apart. */
data class PlaylistEntry(val entryId: String, val item: LibraryEntry)

/** `listen` (article narrations), `music` (uploaded audio) or `podcasts`. */
data class LibraryShelf(val id: String, val count: Int = 0, val seconds: Double = 0.0)

data class LibraryOverview(
    val collections: List<LibraryCollection> = emptyList(),
    val shelves: List<LibraryShelf> = emptyList(),
    /** Started and not finished, latest first. */
    val resume: List<LibraryEntry> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
)

data class LibraryPage(val items: List<LibraryEntry> = emptyList(), val total: Int = 0)

/**
 * Hand an utterance to the conversation (pawn-server), as if no local skill had matched it. Null when
 * no conversation backend is enabled and up.
 */
fun interface ConversationHandOff {
    suspend fun ask(utterance: String, ctx: SkillContext): SkillResult?
}
