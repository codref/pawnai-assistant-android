package com.pawnai.assistant.playback

import android.content.ComponentName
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.session.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The app's one media player (library playback and the radio never overlap), with a media session
 * for the notification and lock screen ([PlaybackService]).
 *
 * - Ducks while the assistant listens, thinks or speaks, fast down and gently back, as on Linux.
 * - Library progress goes to pawn-server every 15 s and on pause, stop, skip and finish, so a
 *   narration resumes where it stopped on any device.
 * - A radio stream that fails moves on to the station's next URL.
 *
 * The player lives on the main thread; every [PlaybackControl] call hops there.
 */
@OptIn(UnstableApi::class)
class PlaybackHub(private val app: PawnApp) : PlaybackControl {
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var exo: ExoPlayer? = null
    private var tracks: List<Track> = emptyList()
    private var radioUrls: MutableList<String> = mutableListOf()
    private var stationName = ""
    private var controller: ListenableFuture<MediaController>? = null
    private var ticker: Job? = null
    private var ramp: Job? = null
    private var duckJob: Job? = null
    private var ducked = false
    private var externalDucks = 0
    private var lastReportMs = 0L

    /** The player, created on first use (main thread only). */
    fun player(): ExoPlayer = exo ?: ExoPlayer.Builder(app)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .also { it.addListener(listener); exo = it }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    override suspend fun playQueue(tracks: List<Track>, append: Boolean) = main {
        if (tracks.isEmpty()) return@main
        val p = player()
        if (append && _state.value.source == PlaybackSource.MEDIA) {
            this.tracks = this.tracks + tracks
            p.addMediaItems(tracks.map(::item))
            publish()
            return@main
        }
        stopNow(report = true)
        this.tracks = tracks
        p.setMediaItems(tracks.map(::item), 0, (tracks[0].startS * 1000).toLong())
        start(PlaybackSource.MEDIA)
        report("playing")
    }

    override suspend fun playRadio(stationId: String, name: String, urls: List<String>, nowPlaying: String) = main {
        if (urls.isEmpty()) return@main
        stopNow(report = true)
        stationName = name
        radioUrls = urls.drop(1).toMutableList()
        player().setMediaItem(stream(urls[0], name))
        _state.value = PlaybackState(PlaybackSource.RADIO, title = name, stationId = stationId, nowPlaying = nowPlaying, ducked = ducked)
        start(PlaybackSource.RADIO)
    }

    override suspend fun pause() = main {
        exo?.pause()
        report("paused")
        publish()
    }

    override suspend fun resume() = main {
        exo?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() }
        publish()
    }

    override suspend fun next(): Boolean = main {
        val p = exo ?: return@main false
        if (!p.hasNextMediaItem()) { stopNow(report = true); return@main false }
        report("stopped")
        p.seekToNextMediaItem()
        true
    }

    override suspend fun prev() = main {
        val p = exo ?: return@main
        report("stopped")
        if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem() else p.seekTo(0)
    }

    override suspend fun seekBy(seconds: Int) = main {
        exo?.let { it.seekTo((it.currentPosition + seconds * 1000L).coerceAtLeast(0)) }
        publish()
    }

    override suspend fun seekTo(seconds: Double) = main {
        exo?.seekTo((seconds * 1000).toLong().coerceAtLeast(0))
        publish()
    }

    override suspend fun stop() = main { stopNow(report = true) }

    /** Duck the player while [block] runs (a `media_play` announcement spoken outside a session). */
    suspend fun <T> duckedWhile(block: suspend () -> T): T {
        main { externalDucks++; applyDuck() }
        try {
            return block()
        } finally {
            main { externalDucks--; applyDuck() }
        }
    }

    /** Volume (0–100) from Settings → Playback, applied now unless ducked. */
    fun setVolume(volume: Int) {
        app.playbackSettings.setVolume(volume)
        app.scope.launch(Dispatchers.Main) { applyDuck(rampMs = 0) }
    }

    // ------------------------------------------------------------------ internals

    private fun item(t: Track) = MediaItem.Builder()
        .setUri(t.url)
        .setMediaId(t.itemId.ifEmpty { t.url })
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist.ifEmpty { null }).setAlbumTitle(t.collection.ifEmpty { null }).build(),
        )
        .build()

    private fun stream(url: String, name: String) = MediaItem.Builder()
        .setUri(url)
        .apply { if (".m3u8" in url) setMimeType(MimeTypes.APPLICATION_M3U8) }
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).setStation(name).setIsPlayable(true).build())
        .build()

    private fun start(source: PlaybackSource) {
        val p = player()
        p.volume = target()
        p.prepare()
        p.play()
        if (_state.value.source != source) _state.update { it.copy(source = source) }
        publish()
        bindSession()
        watchSession()
        ticker?.cancel()
        ticker = app.scope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(TICK_MS)
                if (exo?.isPlaying == true) {
                    publish()
                    if (System.currentTimeMillis() - lastReportMs >= PROGRESS_MS) report("playing")
                }
            }
        }
    }

    private fun stopNow(report: Boolean) {
        if (report && _state.value.source == PlaybackSource.MEDIA) report("stopped")
        ticker?.cancel(); ticker = null
        exo?.let { it.stop(); it.clearMediaItems() }
        tracks = emptyList()
        radioUrls = mutableListOf()
        _state.value = PlaybackState(ducked = ducked)
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
    }

    /** A controller binds [PlaybackService], which puts the session in the notification and lock screen. */
    private fun bindSession() {
        if (controller != null) return
        controller = runCatching {
            MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        }.onFailure { Log.w(TAG, "media session: ${it.message}") }.getOrNull()
    }

    /** Duck while the assistant listens, thinks or speaks. */
    private fun watchSession() {
        if (duckJob != null) return
        duckJob = app.scope.launch(Dispatchers.Main) {
            app.session.state.collect { s ->
                val on = s is SessionState.Listening || s is SessionState.Thinking || s is SessionState.Speaking
                if (on != ducked) { ducked = on; applyDuck() }
            }
        }
    }

    private fun target(): Float {
        val full = app.playbackSettings.current.volume / 100f
        return if (ducked || externalDucks > 0) full * DUCK_FACTOR else full
    }

    private fun applyDuck(rampMs: Long? = null) {
        val p = exo ?: return
        val to = target()
        val ms = rampMs ?: if (ducked || externalDucks > 0) DUCK_MS else RESTORE_MS
        ramp?.cancel()
        _state.update { it.copy(ducked = ducked || externalDucks > 0) }
        if (ms <= 0) { p.volume = to; return }
        val from = p.volume
        ramp = app.scope.launch(Dispatchers.Main) {
            val steps = (ms / 20).coerceAtLeast(1)
            for (i in 1..steps) {
                p.volume = from + (to - from) * i / steps
                delay(20)
            }
        }
    }

    private fun current(): Track? = exo?.currentMediaItemIndex?.let { tracks.getOrNull(it) }

    private fun publish() {
        val p = exo ?: return
        val st = _state.value
        if (st.source == PlaybackSource.NONE) return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0)
        _state.value = if (st.source == PlaybackSource.MEDIA) {
            val t = current()
            st.copy(
                title = t?.title.orEmpty(), artist = t?.artist.orEmpty(), collection = t?.collection.orEmpty(),
                index = p.currentMediaItemIndex, total = tracks.size, paused = !p.playWhenReady,
                positionS = p.currentPosition / 1000.0, durationS = dur ?: t?.seconds ?: 0.0, ducked = ducked || externalDucks > 0,
            )
        } else {
            st.copy(paused = !p.playWhenReady, positionS = p.currentPosition / 1000.0, ducked = ducked || externalDucks > 0)
        }
    }

    /** Library progress to pawn-server, off the main thread; a failure is caught up by the next report. */
    private fun report(state: String, track: Track? = current(), positionS: Double? = null) {
        if (_state.value.source != PlaybackSource.MEDIA && positionS == null) return
        val t = track?.takeIf { it.itemId.isNotEmpty() } ?: return
        val bridge = app.bridgeSettings.current
        if (!bridge.registered) return
        val pos = positionS ?: ((exo?.currentPosition ?: 0L) / 1000.0)
        val seconds = exo?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: t.seconds
        lastReportMs = System.currentTimeMillis()
        val token = app.bridgeSettings.deviceToken
        app.scope.launch(Dispatchers.IO) {
            runCatching { app.bridgeClient.mediaProgress(bridge.deviceId, token, t.itemId, pos, state, seconds, t.title) }
                .onFailure { Log.d(TAG, "progress: ${it.message}") }
        }
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (_state.value.source != PlaybackSource.MEDIA) return
            val p = exo ?: return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                tracks.getOrNull(p.currentMediaItemIndex - 1)?.let { done -> report("finished", done, done.seconds ?: 0.0) }
            }
            val t = current()
            if (t != null && t.startS > 0 && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                p.seekTo((t.startS * 1000).toLong())
            }
            publish()
            report("playing")
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && _state.value.source == PlaybackSource.MEDIA) {
                current()?.let { report("finished", it, it.seconds ?: ((exo?.currentPosition ?: 0) / 1000.0)) }
                stopNow(report = false)
                return
            }
            publish()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = publish()

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            if (_state.value.source != PlaybackSource.RADIO) return
            // ICY StreamTitle ("Artist - Song") replaces the title we set (the station name).
            val title = mediaMetadata.title?.toString()?.trim().orEmpty()
            if (title.isNotEmpty() && !title.equals(stationName, ignoreCase = true)) {
                _state.update { it.copy(nowPlaying = title) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "playback error: ${error.errorCodeName} ${error.message}")
            val p = exo ?: return
            when (_state.value.source) {
                PlaybackSource.RADIO -> {
                    val next = radioUrls.removeFirstOrNull()
                    if (next != null) {
                        p.setMediaItem(stream(next, stationName)); p.prepare(); p.play()
                    } else {
                        _state.update { it.copy(error = error.errorCodeName, paused = true) }
                    }
                }
                PlaybackSource.MEDIA -> if (p.hasNextMediaItem()) {
                    p.seekToNextMediaItem(); p.prepare(); p.play()
                } else {
                    _state.update { it.copy(error = error.errorCodeName, paused = true) }
                }
                PlaybackSource.NONE -> {}
            }
        }
    }

    companion object {
        private const val TAG = "PawnPlayback"
        private const val TICK_MS = 1000L
        private const val PROGRESS_MS = 15_000L
        /** 70 → ~12 on the Linux mpv scale. */
        private const val DUCK_FACTOR = 0.17f
        private const val DUCK_MS = 80L
        private const val RESTORE_MS = 300L
    }
}
