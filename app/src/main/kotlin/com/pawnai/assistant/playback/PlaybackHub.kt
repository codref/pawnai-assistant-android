package com.pawnai.assistant.playback

import android.content.ComponentName
import android.media.AudioDeviceInfo
import android.media.AudioManager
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.skills.radio.Station
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.withTimeoutOrNull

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
class PlaybackHub(private val app: AppContainer) : PlaybackControl {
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
    /** A play() held back until the voice session has released the call route. */
    private var pendingPlay: Job? = null
    private var ducked = false
    private var externalDucks = 0
    private var lastReportMs = 0L
    /** True while our own code changes playWhenReady (see [Player.Listener.onPlayWhenReadyChanged]). */
    private var localChange = false
    private var stopping = false
    private var radioLogo = ""
    private var radioSubtext = ""

    /** What this phone played (the Player page's History and Radio tabs). */
    val history by lazy { PlayHistory(app) }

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
        Log.i(TAG, "playQueue: ${tracks.size} track(s), append=$append, first=${tracks.firstOrNull()?.title}")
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
        history.lastQueue = tracks.map { it.itemId }.filter { it.isNotEmpty() }
        p.setMediaItems(tracks.map(::item), 0, (tracks[0].startS * 1000).toLong())
        start(PlaybackSource.MEDIA)
        remember(tracks[0])
        report("playing")
    }

    override suspend fun playRadio(
        stationId: String, name: String, urls: List<String>, nowPlaying: String, logo: String, subtext: String,
    ) = main {
        Log.i(TAG, "playRadio: $name ($stationId), ${urls.size} url(s)")
        if (urls.isEmpty()) return@main
        stopNow(report = true)
        stationName = name
        radioLogo = logo
        radioSubtext = subtext
        radioUrls = urls.drop(1).toMutableList()
        player().setMediaItem(stream(urls[0], name))
        _state.value = PlaybackState(
            PlaybackSource.RADIO, title = name, stationId = stationId, nowPlaying = nowPlaying, ducked = ducked, logo = logo, subtext = subtext,
        )
        start(PlaybackSource.RADIO)
        if (stationId.isNotEmpty()) history.touch(HistoryEntry(HistoryEntry.KIND_RADIO, stationId, name, artist = subtext, logo = logo))
    }

    override suspend fun pause() = main {
        if (exo?.playWhenReady == true) localChange = true
        exo?.pause()
        report("paused")
        publish()
    }

    override suspend fun resume() {
        val loaded = main {
            Log.i(TAG, "resume: player state=${exo?.playbackState} items=${exo?.mediaItemCount}")
            val p = exo?.takeIf { it.mediaItemCount > 0 && _state.value.source != PlaybackSource.NONE } ?: return@main false
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            playWhenRouteFree(p)
            publish()
            true
        }
        // Nothing loaded (app restarted, stopped from the notification): play the last thing again.
        if (!loaded) history.entries.value.firstOrNull()?.let { replay(it) }
    }

    override suspend fun skipTo(index: Int) = main {
        val p = exo ?: return@main
        if (_state.value.source != PlaybackSource.MEDIA || index !in tracks.indices || index == p.currentMediaItemIndex) return@main
        report("stopped")
        p.seekTo(index, (tracks[index].startS * 1000).toLong())
        if (!p.playWhenReady) playWhenRouteFree(p)
        publish()
    }

    override suspend fun removeAt(index: Int) = main {
        val p = exo ?: return@main
        if (_state.value.source != PlaybackSource.MEDIA || index !in tracks.indices) return@main
        if (tracks.size == 1) { stopNow(report = true); return@main }
        if (index == p.currentMediaItemIndex) report("stopped")
        tracks = tracks.toMutableList().also { it.removeAt(index) }
        p.removeMediaItem(index)
        history.lastQueue = tracks.map { it.itemId }.filter { it.isNotEmpty() }
        publish()
    }

    override suspend fun move(from: Int, to: Int) = main {
        val p = exo ?: return@main
        if (_state.value.source != PlaybackSource.MEDIA || from !in tracks.indices || to !in tracks.indices || from == to) return@main
        tracks = tracks.toMutableList().also { it.add(to, it.removeAt(from)) }
        p.moveMediaItem(from, to)
        history.lastQueue = tracks.map { it.itemId }.filter { it.isNotEmpty() }
        publish()
    }

    override suspend fun playNext(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val inserted = main {
            val p = exo
            if (p == null || _state.value.source != PlaybackSource.MEDIA) return@main false
            val at = (p.currentMediaItemIndex + 1).coerceIn(0, this.tracks.size)
            this.tracks = this.tracks.toMutableList().also { it.addAll(at, tracks) }
            p.addMediaItems(at, tracks.map(::item))
            history.lastQueue = this.tracks.map { it.itemId }.filter { it.isNotEmpty() }
            publish()
            true
        }
        if (!inserted) playQueue(tracks, append = false)
    }

    /**
     * Play a [HistoryEntry] again, resolving it afresh: a library item through pawn-server (its signed
     * link has expired, and the server knows where the user stopped), a station through TuneIn.
     * Returns a short error for the UI, or null when it started.
     */
    suspend fun replay(entry: HistoryEntry): String? = try {
        if (entry.radio) {
            val urls = withContext(Dispatchers.IO) { com.pawnai.assistant.skills.radio.TuneIn().tune(entry.id) }
            if (urls.isEmpty()) "station unavailable" else {
                playRadio(entry.id, entry.title, urls, "", entry.logo, entry.artist)
                app.playbackSettings.saveLast(Station(entry.id, entry.title, subtext = entry.artist, logo = entry.logo))
                null
            }
        } else {
            val got = app.library.resolve(mapOf("item_id" to entry.id), app.language.state.value.current)
            when {
                got.queue.isNotEmpty() -> { playQueue(got.queue); null }
                got.pending -> "being narrated: it starts when ready"
                else -> got.say.ifBlank { "not in the library any more" }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "replay ${entry.key}: ${e.message}")
        "can't reach ${if (entry.radio) "TuneIn" else "Pawn"}"
    }

    /** The last library queue again, item by item from the server. */
    suspend fun replayLastQueue(): String? {
        val ids = history.lastQueue.take(MAX_REPLAY)
        if (ids.isEmpty()) return "no queue to replay"
        val lang = app.language.state.value.current
        val lib = app.library
        val tracks = ids.mapNotNull { id ->
            runCatching { lib.resolve(mapOf("item_id" to id), lang).queue.firstOrNull() }.getOrNull()
        }
        if (tracks.isEmpty()) return "can't reach Pawn"
        playQueue(tracks)
        return null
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
        Log.i(TAG, "seekTo $seconds s: player state=${exo?.playbackState}")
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
            MediaMetadata.Builder()
                .setTitle(t.title)
                .setDisplayTitle(t.title)
                .setArtist(t.artist.ifEmpty { t.collection.ifEmpty { null } })
                .setAlbumTitle(t.collection.ifEmpty { null })
                .setArtworkData(NotificationArt.png(t.collection.ifEmpty { t.title }, t.kind.ifEmpty { "pawn" }, NotificationArt.CYAN), MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                .setIsPlayable(true)
                .build(),
        )
        .build()

    private fun stream(url: String, name: String) = MediaItem.Builder()
        .setUri(url)
        .apply { if (".m3u8" in url) setMimeType(MimeTypes.APPLICATION_M3U8) }
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(name)
                .setStation(name)
                .setArtist(radioSubtext.ifEmpty { "Radio" })
                .apply {
                    // A station logo when there is one (the session loads it), else our own tile.
                    if (radioLogo.startsWith("http")) setArtworkUri(Uri.parse(radioLogo))
                    else setArtworkData(NotificationArt.png(name, "radio", NotificationArt.AMBER), MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                .setIsPlayable(true)
                .build(),
        )
        .build()

    private fun start(source: PlaybackSource) {
        val p = player()
        p.volume = target()
        p.prepare()
        playWhenRouteFree(p)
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

    /**
     * Start [p] once no voice session holds the call path. A session on a Bluetooth headset keeps it
     * on SCO (HFP, "in a call"); starting media on top of that makes the headset flip SCO→A2DP while
     * it is still in its call profile, and some (Jabra Speak2) stay in call mode and play nothing.
     * So: end the session ourselves, wait for the call path to be torn down, give the headset a
     * moment to leave the call, then play.
     */
    private fun playWhenRouteFree(p: ExoPlayer) {
        pendingPlay?.cancel()
        if (!callPathHeld()) { pendingPlay = null; p.play(); return }
        if (p.playWhenReady) localChange = true
        p.playWhenReady = false
        pendingPlay = app.scope.launch(Dispatchers.Main) {
            Log.i(TAG, "play: waiting for the voice session to release the call path")
            if (app.session.running) app.session.stop("media playback")
            withTimeoutOrNull(ROUTE_FREE_MAX_MS) {
                while (callPathHeld()) delay(100)
                delay(ROUTE_SETTLE_MS)
            } ?: Log.w(TAG, "play: call path still held after $ROUTE_FREE_MAX_MS ms, playing anyway")
            pendingPlay = null
            if (exo === p) p.play()
            Log.i(TAG, "play: started after the call path was released")
            publish()
        }
    }

    private fun callPathHeld(): Boolean {
        if (app.session.running || app.session.state.value != SessionState.Idle) return true
        val am = app.getSystemService(AudioManager::class.java)
        if (am.mode == AudioManager.MODE_IN_COMMUNICATION) return true
        return am.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    }

    private fun stopNow(report: Boolean) {
        stopping = true
        try { stopNowInner(report) } finally { stopping = false }
    }

    private fun stopNowInner(report: Boolean) {
        if (pendingPlay != null) Log.i(TAG, "stop: dropping a play still waiting for the call path")
        pendingPlay?.cancel(); pendingPlay = null
        if (report && _state.value.source == PlaybackSource.MEDIA) report("stopped")
        ticker?.cancel(); ticker = null
        exo?.let { it.stop(); it.clearMediaItems() }
        tracks = emptyList()
        radioUrls = mutableListOf()
        radioLogo = ""; radioSubtext = ""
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

    private fun remember(t: Track) {
        if (t.itemId.isEmpty()) return
        history.touch(
            HistoryEntry(HistoryEntry.KIND_MEDIA, t.itemId, t.title, t.artist, t.collection, positionS = t.startS, durationS = t.seconds ?: 0.0),
        )
    }

    private fun publish() {
        val p = exo ?: return
        val st = _state.value
        if (st.source == PlaybackSource.NONE) return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0)
        _state.value = if (st.source == PlaybackSource.MEDIA) {
            val t = current()
            st.copy(
                title = t?.title.orEmpty(), artist = t?.artist.orEmpty(), collection = t?.collection.orEmpty(),
                index = p.currentMediaItemIndex, total = tracks.size, paused = !p.playWhenReady && pendingPlay == null,
                positionS = p.currentPosition / 1000.0, durationS = dur ?: t?.seconds ?: 0.0, ducked = ducked || externalDucks > 0,
                queue = tracks, waiting = pendingPlay != null, bufferedS = p.bufferedPosition / 1000.0,
            )
        } else {
            st.copy(
                paused = !p.playWhenReady && pendingPlay == null, positionS = p.currentPosition / 1000.0, ducked = ducked || externalDucks > 0,
                logo = radioLogo, subtext = radioSubtext, waiting = pendingPlay != null,
            )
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
        history.progress(HistoryEntry.KIND_MEDIA, t.itemId, pos, seconds ?: 0.0)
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
            t?.let(::remember)
            publish()
            report("playing")
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Our own pause/hold set [localChange]; anything else came from the notification, the lock
            // screen or a headset button, which drive the player directly: tell pawn-server too.
            val local = localChange
            localChange = false
            publish()
            if (local || pendingPlay != null || _state.value.source != PlaybackSource.MEDIA) return
            if (exo?.playbackState == Player.STATE_IDLE) return
            report(if (playWhenReady) "playing" else "paused")
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            Log.d(TAG, "player state $playbackState, playWhenReady=${exo?.playWhenReady}, suppressed=${exo?.playbackSuppressionReason}")
            if (playbackState == Player.STATE_ENDED && _state.value.source == PlaybackSource.MEDIA) {
                current()?.let { report("finished", it, it.seconds ?: ((exo?.currentPosition ?: 0) / 1000.0)) }
                stopNow(report = false)
                return
            }
            // Stopped from the notification or lock screen (the session calls player.stop() itself):
            // the hub must stop too, or the card stays "paused" and the server thinks it still plays.
            val p = exo
            if (playbackState == Player.STATE_IDLE && p != null && p.playerError == null &&
                _state.value.source != PlaybackSource.NONE && pendingPlay == null && !stopping
            ) {
                Log.i(TAG, "stopped outside the app (notification / lock screen)")
                stopNow(report = true)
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
        /** Longest wait for a session to let go of the call path before playing anyway. */
        private const val ROUTE_FREE_MAX_MS = 4000L
        /** After SCO is down: time for a Bluetooth headset to leave its call profile and take A2DP. */
        private const val ROUTE_SETTLE_MS = 700L
        private const val PROGRESS_MS = 15_000L
        /** Library items re-resolved by "replay the last queue". */
        private const val MAX_REPLAY = 20
        /** 70 → ~12 on the Linux mpv scale. */
        private const val DUCK_FACTOR = 0.17f
        private const val DUCK_MS = 80L
        private const val RESTORE_MS = 300L
    }
}
