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
)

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
) {
    val playing get() = source != PlaybackSource.NONE
    /** Tracks after the current one. */
    val remaining get() = (total - index - 1).coerceAtLeast(0)
}

/** The app's player, as skills see it. Calls may suspend while they hop to the player's thread. */
interface PlaybackControl {
    val state: StateFlow<PlaybackState>

    /** Play [tracks] now ([append] = after the current queue). Stops the radio. */
    suspend fun playQueue(tracks: List<Track>, append: Boolean = false)
    /** Play a live stream; the next URL is tried when one fails. Stops library playback. */
    suspend fun playRadio(stationId: String, name: String, urls: List<String>, nowPlaying: String = "")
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
}

/** pawn-server's library (`POST /v1/devices/{id}/media/resolve`). */
interface MediaLibrary {
    /** This phone is registered with pawn-server (the library needs the device token). */
    fun linked(): Boolean

    /**
     * What to play for [target] (`{shelf|latest|collection|query, kind?}`). Throws when the server
     * cannot be reached or rejects the request.
     */
    suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved
}

/** [say] is spoken before the queue starts; [pending] = narrations being made, which arrive later. */
data class MediaResolved(val say: String, val queue: List<Track>, val pending: Boolean)

/**
 * Hand an utterance to the conversation (pawn-server), as if no local skill had matched it. Null when
 * no conversation backend is enabled and up.
 */
fun interface ConversationHandOff {
    suspend fun ask(utterance: String, ctx: SkillContext): SkillResult?
}
