package com.pawnai.assistant.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.player.QueueEntry
import com.pawnai.assistant.sdk.RepeatMode

/**
 * The one ExoPlayer: a list of queue entries or one radio stream, its volume and its effects. Knows
 * nothing of servers or sharing. Main thread only.
 */
@OptIn(UnstableApi::class)
class PlayerEngine(private val app: AppContainer, private val events: Events) {
    interface Events {
        /** Another entry is on; [ended] = the previous one was heard to its end. */
        fun onEntry(key: String, previous: String, ended: Boolean)
        /** The last entry was heard to its end, or [holdAtEnd] was on and this one was. */
        fun onHeld(key: String)
        fun onFailed(error: PlaybackException)
        fun onStreamTitle(title: String)
        /** Play, pause, buffering, a longer or shorter item: something to show. */
        fun onChange()
        /** Paused or started by the system: another app, unplugged headphones. */
        fun onSystemPause(playing: Boolean)
    }

    val spectrum = SpectrumTap()
    private val fx = SoundFx()
    private var exo: ExoPlayer? = null
    private val sessionId = Util.generateAudioSessionIdV21(app)
    /** Queue keys, in step with the player's list. Empty while a stream is on. */
    private var keys: List<String> = emptyList()
    private var last = ""
    private var ours = false
    private var level = 1f

    /** The crossfade's share of the volume. */
    var fade = 1f
        set(v) { field = v; exo?.volume = level * v }

    /** The player, created on first use. */
    fun player(): ExoPlayer = exo ?: build().also { exo = it; it.addListener(listener); applyFx() }

    /** Another player with the same sound settings, for the end of a song while the next one starts. */
    fun spare(): ExoPlayer = build(tap = false, focus = false)

    private fun build(tap: Boolean = true, focus: Boolean = true): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(app) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .apply { if (tap) setAudioProcessors(arrayOf(TeeAudioProcessor(spectrum))) }
                    .build()
        }
        return ExoPlayer.Builder(app, renderers, DefaultMediaSourceFactory(app.audioStore.source))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ focus,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(BACK_MS)
            .setSeekForwardIncrementMs(FORWARD_MS)
            .build()
            .also { it.audioSessionId = sessionId }
    }

    val key: String get() = exo?.currentMediaItemIndex?.let(keys::getOrNull).orEmpty()
    val loaded: Boolean get() = (exo?.mediaItemCount ?: 0) > 0
    val wantsToPlay: Boolean get() = exo?.playWhenReady == true
    val isPlaying: Boolean get() = exo?.isPlaying == true
    val buffering: Boolean get() = exo?.playbackState == Player.STATE_BUFFERING
    val positionS: Double get() = (exo?.currentPosition ?: 0L) / 1000.0
    val bufferedS: Double get() = (exo?.bufferedPosition ?: 0L) / 1000.0
    val durationS: Double get() = exo?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: 0.0

    // ── what is loaded ──

    /** Load the entries that have sound and stand at [key], [atS] seconds in. Does not start. */
    fun load(entries: List<QueueEntry>, key: String, atS: Double) {
        val list = entries.filter { it.audio }
        val at = list.indexOfFirst { it.key == key }.coerceAtLeast(0)
        keys = list.map { it.key }
        last = keys.getOrNull(at).orEmpty()
        val p = player()
        p.pauseAtEndOfMediaItems = false
        p.setMediaItems(list.map(::item), at, (atS * 1000).toLong())
        p.prepare()
    }

    /** The queue changed around what is playing: change the list without a gap in the sound. */
    fun sync(entries: List<QueueEntry>) {
        val p = exo ?: return
        val list = entries.filter { it.audio }
        val now = keys.getOrNull(p.currentMediaItemIndex) ?: return
        val at = list.indexOfFirst { it.key == now }
        if (at < 0) return
        val here = p.currentMediaItemIndex
        val after = list.drop(at + 1)
        val had = keys.drop(here + 1)
        val same = had.zip(after).takeWhile { (a, b) -> a == b.key }.size
        if (same < had.size) p.removeMediaItems(here + 1 + same, p.mediaItemCount)
        if (same < after.size) p.addMediaItems(after.drop(same).map(::item))
        val before = list.take(at)
        if (keys.take(here) != before.map { it.key }) {
            if (here > 0) p.removeMediaItems(0, here)
            if (before.isNotEmpty()) p.addMediaItems(0, before.map(::item))
        }
        keys = list.map { it.key }
    }

    /** The server gave the entries their keys. */
    fun rekey(name: (String) -> String) { keys = keys.map(name); last = name(last) }

    fun stream(url: String, name: String, by: String, logo: String) {
        keys = emptyList(); last = ""
        val p = player()
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.pauseAtEndOfMediaItems = false
        p.setPlaybackSpeed(1f)
        p.setMediaItem(
            MediaItem.Builder().setUri(url)
                .apply { if (".m3u8" in url) setMimeType(MimeTypes.APPLICATION_M3U8) }
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(name).setStation(name).setArtist(by.ifEmpty { "Radio" })
                        .setArtworkUri(Covers.uri("", logo, name)).setIsPlayable(true).build(),
                )
                .build(),
        )
        p.prepare()
    }

    fun unload() {
        keys = emptyList(); last = ""
        val p = exo ?: return
        p.stop()
        p.clearMediaItems()
        fade = 1f
    }

    private fun item(e: QueueEntry): MediaItem = MediaItem.Builder()
        .setUri(MediaLinks.uri(e.itemId))
        .setMediaId(e.itemId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(e.title)
                .setDisplayTitle(e.title)
                .setArtist(e.artist.ifEmpty { e.collection.ifEmpty { null } })
                .setAlbumTitle(e.album.ifEmpty { e.collection.ifEmpty { null } })
                .setArtworkUri(cover(e))
                .setIsPlayable(true)
                .build(),
        )
        .build()

    private fun cover(e: QueueEntry): Uri =
        Covers.uri(e.itemId, e.coverUrl.takeIf { it.isNotEmpty() }?.let(app.device::absolute).orEmpty(), e.coverSeed)

    // ── transport ──

    fun play() = locally {
        if (it.playbackState == Player.STATE_IDLE) it.prepare()
        it.play()
    }
    fun pause() = locally { it.pause() }
    fun seek(seconds: Double) { exo?.seekTo((seconds * 1000).toLong().coerceAtLeast(0)) }

    /** Stand at [key], [atS] seconds in; plays on if it was playing. */
    fun jump(key: String, atS: Double) {
        val p = exo ?: return
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return
        p.seekTo(i, (atS * 1000).toLong())
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
    }

    fun setRepeat(mode: RepeatMode) {
        exo?.repeatMode = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
    }

    fun setSpeed(speed: Float) { exo?.let { if (it.playbackParameters.speed != speed) it.setPlaybackSpeed(speed) } }

    /** Stop at the end of the current entry instead of going on ([Events.onHeld]). */
    fun holdAtEnd(on: Boolean) { exo?.let { if (it.pauseAtEndOfMediaItems != on) it.pauseAtEndOfMediaItems = on } }

    fun setLevel(volume: Float) { level = volume; exo?.volume = volume * fade }
    val volume: Float get() = level

    fun applyFx() { if (exo != null) fx.apply(sessionId, app.playbackSettings.current) }

    private inline fun locally(block: (ExoPlayer) -> Unit) {
        val p = exo ?: return
        ours = true
        try { block(p) } finally { ours = false }
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (keys.isEmpty() || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            val previous = last
            last = key
            val ended = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            if (previous != last || ended) events.onEntry(last, previous, ended)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) { events.onHeld(key); return }
            if (!ours && loaded) events.onSystemPause(playWhenReady)
            events.onChange()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            Log.d(TAG, "player state $playbackState, playWhenReady=${exo?.playWhenReady}, suppressed=${exo?.playbackSuppressionReason}")
            if (playbackState == Player.STATE_ENDED && keys.isNotEmpty() && exo?.playWhenReady == true) events.onHeld(key)
            events.onChange()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = events.onChange()

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            // A stream's own title ("Artist - Song") replaces the one we set.
            if (keys.isEmpty() && loaded) events.onStreamTitle(mediaMetadata.title?.toString()?.trim().orEmpty())
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "playback error: ${error.errorCodeName} ${error.message}")
            events.onFailed(error)
        }
    }

    companion object {
        private const val TAG = "PawnPlayback"
        const val BACK_MS = 15_000L
        const val FORWARD_MS = 30_000L
    }
}
