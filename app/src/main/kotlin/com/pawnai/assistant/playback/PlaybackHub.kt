package com.pawnai.assistant.playback

import android.content.ComponentName
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.player.Crossfade
import com.pawnai.assistant.player.Follower
import com.pawnai.assistant.player.Holder
import com.pawnai.assistant.player.KeyAlias
import com.pawnai.assistant.player.Local
import com.pawnai.assistant.player.Order
import com.pawnai.assistant.player.QueueEdit
import com.pawnai.assistant.player.QueueEntry
import com.pawnai.assistant.player.QueueRules
import com.pawnai.assistant.player.QueueState
import com.pawnai.assistant.player.Sleep
import com.pawnai.assistant.player.SleepRules
import com.pawnai.assistant.player.Step
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.skills.radio.Station
import com.pawnai.assistant.skills.radio.TuneIn
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The station that is on. */
data class RadioNow(val id: String, val name: String, val logo: String = "", val subtext: String = "", val nowPlaying: String = "")

/** Everything the player's screens show. */
data class Deck(
    /** The queue, wherever it plays: its position and state are the live ones. */
    val queue: QueueState = QueueState(),
    val radio: RadioNow? = null,
    /** The queue's sound comes (or would, unpaused) from this phone. */
    val here: Boolean = false,
    /** Another device that plays the queue; "" = none. */
    val remote: String = "",
    val playing: Boolean = false,
    /** Held back until the voice session releases the call audio path. */
    val waiting: Boolean = false,
    val buffering: Boolean = false,
    val positionS: Double = 0.0,
    /** When [positionS] was true ([SystemClock.elapsedRealtime]). */
    val atMs: Long = 0,
    val durationS: Double = 0.0,
    val bufferedS: Double = 0.0,
    val speed: Float = 1f,
    val sleep: Sleep? = null,
    val ducked: Boolean = false,
    val link: QueueLink = QueueLink.IDLE,
    val error: String = "",
) {
    val current: QueueEntry? get() = if (radio == null) queue.current else null
    val empty: Boolean get() = radio == null && queue.empty
    /** Where the needle is by now. */
    fun positionNow(nowMs: Long = SystemClock.elapsedRealtime()): Double {
        val moved = if (playing && !buffering && !waiting) (nowMs - atMs).coerceAtLeast(0) / 1000.0 * speed else 0.0
        return (positionS + moved).let { if (durationS > 0) it.coerceAtMost(durationS) else it }
    }
}

/**
 * The app's player: the library queue and the radio, never both at once.
 *
 * The queue is the one all the user's devices share ([SharedQueue]). What is done here happens at once
 * and is then sent; what is done elsewhere arrives and is followed ([Follower]). Without a connection
 * it is simply this phone's queue: on the way back, a phone that is playing keeps its queue and gives
 * it to the others, a silent one takes theirs.
 *
 * Lives on the main thread; every [PlaybackControl] call hops there.
 */
@OptIn(UnstableApi::class)
class PlaybackHub(private val app: AppContainer) : PlaybackControl {
    private val _state = MutableStateFlow(PlaybackState())
    /** What skills see. */
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()
    private val _deck = MutableStateFlow(Deck())
    /** What screens see. */
    val deck: StateFlow<Deck> = _deck.asStateFlow()

    private val settings get() = app.playbackSettings.current
    private val engine = PlayerEngine(app, EngineEvents())
    private val fader = Crossfader(engine, app.scope)
    private val server = SharedQueue(app.device, app.scope, ::onServerState)
    private val store = QueueStore(app)
    private val alias = KeyAlias()
    private var follower = Follower(app.device.playerId)

    private var queue = QueueState()
    private var dirty = false
    private val heard = LinkedHashMap<String, Heard>()
    private var here = false
    private var radio: RadioNow? = null
    private var radioUrls = mutableListOf<String>()
    private var error = ""
        set(v) { field = v; errorAtMs = SystemClock.elapsedRealtime() }
    private var errorAtMs = 0L
    private var songSpeed = 1f
    private var sleep: Sleep? = null
    /** We silenced another device from here: "play" goes back to it. */
    private var hushedAt = 0L

    private var controller: ListenableFuture<MediaController>? = null
    private var ticker: Job? = null
    private var ramp: Job? = null
    private var duckJob: Job? = null
    /** A play held back until the voice session has released the call route. */
    private var pendingPlay: Job? = null
    private var ducked = false
    private var externalDucks = 0
    private var lastReportMs = 0L
    private var lastSaveMs = 0L
    private var watched = false
    private var pausedAt = 0L
    private var lookedAtDownloads = false
    /** The entry whose end has been melted, or tried to. */
    private var faded = ""

    /** What this phone played. */
    val history by lazy { PlayHistory(app) }

    /** The bars on the screen; see [SpectrumTap.levels]. */
    fun spectrum(out: FloatArray): Boolean = engine.isPlaying && engine.spectrum.levels(out)

    /** The app is on screen: keep up with the other devices. */
    fun watch(on: Boolean) {
        app.scope.launch(Dispatchers.Main) {
            watched = on
            followServer()
            if (!on) return@launch
            if (!lookedAtDownloads) { lookedAtDownloads = true; app.downloads.load() }
            app.likes.sync()
        }
    }

    private fun followServer() =
        server.follow(watched || here && (engine.wantsToPlay || pendingPlay != null || System.currentTimeMillis() - pausedAt < REST_MS))

    /** Paused with the screen off: stop listening after a while, the server can still send a command. */
    private fun rest() {
        pausedAt = System.currentTimeMillis()
        app.scope.launch(Dispatchers.Main) { delay(REST_MS + 1000); followServer() }
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    // ── playing ──

    override suspend fun playQueue(tracks: List<Track>, append: Boolean) {
        if (tracks.isEmpty()) return
        if (append && state.value.source == PlaybackSource.MEDIA) { enqueue(tracks, next = false); return }
        playFrom(tracks, 0)
    }

    /** Replace the queue and play from [index], [atS] seconds in (null = where the item says). */
    suspend fun playFrom(tracks: List<Track>, index: Int, atS: Double? = null, shuffle: Boolean? = null) = main {
        Log.i(TAG, "play: ${tracks.size} track(s) from $index")
        if (tracks.isEmpty()) return@main
        val entries = entries(tracks)
        val first = entries[index.coerceIn(entries.indices)]
        if (shuffle != null && shuffle != queue.shuffle) edit(QueueEdit.Shuffle(shuffle), quiet = true)
        play(QueueEdit.Replace(entries, entries.indexOf(first), atS ?: QueueRules.startAt(first), play = true))
    }

    private fun play(replace: QueueEdit.Replace) {
        leaveRadio()
        reportNow()
        hushedAt = 0
        queue = QueueRules.edit(queue, replace).copy(holder = me())
        start(queue.positionS)
        send(replace)
    }

    /** Make the sound here: [queue]'s current entry, or the first one after it that has any. */
    private fun start(atS: Double) {
        error = ""
        val at = queue.current?.takeIf { it.audio }?.key ?: QueueRules.nextKey(queue.entries, queue.currentKey, queue.repeat, auto = false)
        if (at.isEmpty()) { error = "nothing here has audio yet"; publish(); return }
        val second = if (at == queue.currentKey) atS else queue.entry(at)?.let { QueueRules.startAt(it) } ?: 0.0
        queue = queue.copy(currentKey = at, positionS = second, playing = true, holder = me())
        here = true
        engine.load(queue.entries, at, second)
        engine.setRepeat(queue.repeat)
        begin()
        entered()
    }

    private fun begin() {
        engine.setLevel(target())
        playWhenRouteFree()
        bindSession()
        watchSession()
        tick()
        followServer()
        publish()
    }

    override suspend fun playRadio(
        stationId: String, name: String, urls: List<String>, nowPlaying: String, logo: String, subtext: String,
    ) = main {
        Log.i(TAG, "playRadio: $name ($stationId), ${urls.size} url(s)")
        if (urls.isEmpty()) return@main
        putAside()
        error = ""
        sleep = sleep.takeIf { it is Sleep.At }
        radio = RadioNow(stationId, name, logo, subtext, nowPlaying)
        radioUrls = urls.drop(1).toMutableList()
        engine.stream(urls[0], name, subtext, logo)
        begin()
        if (stationId.isNotEmpty()) history.touch(HistoryEntry(HistoryEntry.KIND_RADIO, stationId, name, artist = subtext, logo = logo))
    }

    override suspend fun pause() = main {
        val remote = remoteName()
        when {
            here || radio != null -> { holdPlay(); fader.cancel(); engine.pause(); reportNow(playing = false); publish(); save(); rest() }
            remote.isNotEmpty() -> {
                hushedAt = System.currentTimeMillis()
                queue = queue.copy(playing = false)
                publish()
                order("pause")
            }
        }
    }

    override val canResume: Boolean get() = !queue.empty || state.value.playing || history.entries.value.isNotEmpty()

    override suspend fun resume() {
        val done = main {
            when {
                here || radio != null -> { playWhenRouteFree(); publish(); true }
                remoteName().isNotEmpty() -> true // it is playing, there
                elsewhere() != null && System.currentTimeMillis() - hushedAt < HUSH_MS -> {
                    queue = queue.copy(playing = true); publish(); order("play"); true
                }
                else -> false
            }
        }
        if (done || playHere()) return
        // No queue at all: the last thing that was on.
        history.entries.value.firstOrNull()?.let { replay(it) }
    }

    suspend fun toggle() = if (main { _deck.value.playing }) pause() else resume()

    override suspend fun playHere(): Boolean {
        if (queue.empty && server.shared) runCatching { server.fetch() }.getOrNull()?.let { s -> main { onServerState(s, false) } }
        return main {
            if (queue.empty) return@main false
            if (here) { playWhenRouteFree(); publish(); return@main true }
            leaveRadio()
            hushedAt = 0
            val entry = queue.current ?: queue.entries.first().also { queue = queue.copy(currentKey = it.key, positionS = 0.0) }
            start(QueueRules.startAt(entry, queue.positionS))
            if (engine.key.isEmpty()) return@main false
            claim()
            true
        }
    }

    /** `media_play` from the server: it has put this in the shared queue for us already. */
    suspend fun takeFromServer(tracks: List<Track>, append: Boolean) {
        app.links.offer(tracks)
        val theirs = if (server.shared) runCatching { server.fetch() }.getOrNull() else null
        val known = theirs != null && tracks.first().itemId.let { id -> if (append) theirs.entries.any { it.itemId == id } else theirs.current?.itemId == id }
        if (theirs == null || !known) { playQueue(tracks, append); return }
        if (append) { main { onServerState(theirs, false) }; return }
        main {
            leaveRadio()
            if (here) { reportNow(playing = false); quiet() }
            queue = theirs
        }
        playHere()
    }

    override suspend fun next(): Boolean = main {
        when {
            radio != null -> false
            here -> {
                val to = QueueRules.nextKey(queue.entries, engine.key, queue.repeat, auto = false)
                if (to.isEmpty()) { reportNow(playing = false); quiet(); false } else { goTo(to); true }
            }
            else -> step(QueueRules.nextKey(queue.entries, queue.currentKey, queue.repeat, auto = false), "next")
        }
    }

    override suspend fun prev() = main {
        if (radio != null) return@main
        if (here) {
            // Back to the start of the track first, as every player does.
            val to = if (engine.positionS > REWIND_S) "" else QueueRules.prevKey(queue.entries, engine.key, queue.repeat)
            if (to.isEmpty()) { fader.cancel(); engine.seek(0.0); reportNow() } else goTo(to)
            publish()
        } else {
            step(QueueRules.prevKey(queue.entries, queue.currentKey, queue.repeat), "prev")
        }
    }

    /** Move the queue's needle while this phone is not the one playing. */
    private fun step(to: String, op: String): Boolean {
        val entry = queue.entry(to) ?: return false
        queue = queue.copy(currentKey = to, positionS = QueueRules.startAt(entry))
        publish()
        order(op)
        return true
    }

    /** Play the entry [key] now, wherever the queue plays. */
    suspend fun jump(key: String) {
        val known = main {
            val entry = queue.entry(key) ?: return@main null
            when {
                here -> { goTo(key); playWhenRouteFree(); publish(); true }
                remoteName().isNotEmpty() -> { queue = queue.copy(currentKey = key, positionS = QueueRules.startAt(entry)); publish(); order("jump", key); true }
                else -> { queue = queue.copy(currentKey = key, positionS = 0.0); false }
            }
        }
        if (known == false) playHere()
    }

    /** Stand at [key] on this phone. */
    private fun goTo(key: String) {
        val entry = queue.entry(key) ?: return
        fader.cancel()
        reportNow()
        engine.jump(key, QueueRules.startAt(entry))
    }

    override suspend fun seekBy(seconds: Int) {
        val at = main { if (radio == null) _deck.value.positionNow() else null } ?: return
        seekTo(at + seconds)
    }

    override suspend fun seekTo(seconds: Double) = main {
        val at = seconds.coerceAtLeast(0.0)
        when {
            radio != null -> {}
            here -> { fader.cancel(); engine.seek(at); reportNow(); publish() }
            else -> {
                queue = queue.copy(positionS = at)
                publish()
                if (server.shared) order("seek", seconds = at.toInt().toString()) else save()
            }
        }
    }

    override suspend fun stop() = main {
        if (remoteName().isNotEmpty()) order("pause").also { queue = queue.copy(playing = false) }
        if (here) reportNow(playing = false)
        quiet()
    }

    // ── the queue ──

    private fun entries(tracks: List<Track>): List<QueueEntry> {
        app.links.offer(tracks)
        return tracks.map { QueueEntry.of(it, alias.fresh()) }
    }

    suspend fun enqueue(tracks: List<Track>, next: Boolean) = main {
        if (tracks.isNotEmpty()) edit(QueueEdit.Insert(entries(tracks), next))
    }

    override suspend fun playNext(tracks: List<Track>) {
        if (state.value.source == PlaybackSource.MEDIA) enqueue(tracks, next = true) else playQueue(tracks)
    }

    suspend fun removeKeys(keys: Set<String>) = main { edit(QueueEdit.Remove(keys)) }
    suspend fun moveKey(key: String, before: String) = main { edit(QueueEdit.Move(key, before)) }
    suspend fun clearPlayed() = main { edit(QueueEdit.ClearPlayed) }
    suspend fun clear() = main { edit(QueueEdit.Clear) }

    /** Put a queue back as it was (undo). */
    suspend fun restore(before: QueueState) = main {
        val entries = before.entries.map { it.copy(key = alias.fresh()) }
        if (entries.isEmpty()) return@main
        val index = before.index.coerceAtLeast(0)
        val replace = QueueEdit.Replace(entries, index, if (here && before.currentKey == engine.key) engine.positionS else before.positionS, play = _deck.value.playing && here)
        if (!here) { edit(replace); return@main }
        // The same track goes on: only the list around it changes.
        val now = queue.entry(engine.key)?.itemId
        if (now != null && entries[index].itemId == now) {
            engine.rekey { if (it == engine.key) entries[index].key else it }
            queue = queue.copy(entries = entries, currentKey = entries[index].key, original = emptyList())
            engine.sync(entries)
            publish(); save(); send(replace)
        } else play(replace.copy(play = true))
    }

    override suspend fun skipTo(index: Int) { queue.entries.getOrNull(index)?.let { jump(it.key) } }
    override suspend fun removeAt(index: Int) { queue.entries.getOrNull(index)?.let { removeKeys(setOf(it.key)) } }
    override suspend fun move(from: Int, to: Int) {
        val entry = queue.entries.getOrNull(from) ?: return
        val rest = queue.entries - entry
        moveKey(entry.key, rest.getOrNull(to)?.key.orEmpty())
    }

    override suspend fun setShuffle(on: Boolean) = main { edit(QueueEdit.Shuffle(on)) }
    override suspend fun setRepeat(mode: RepeatMode) = main { edit(QueueEdit.Repeat(mode)) }

    /** Do [edit] here now and send it. */
    private fun edit(edit: QueueEdit, quiet: Boolean = false) {
        if (here) queue = queue.copy(currentKey = engine.key, positionS = engine.positionS)
        // The server deals the cards: wait for its order rather than show two.
        if (edit is QueueEdit.Shuffle && server.link.value == QueueLink.ONLINE && !quiet) {
            queue = queue.copy(shuffle = edit.on)
            publish()
            send(edit, late = true)
            return
        }
        queue = QueueRules.edit(queue, edit)
        settle()
        publish()
        save()
        send(edit)
    }

    /** Make the player match [queue] after a change to the list. */
    private fun settle() {
        if (!here) return
        fader.cancel()
        engine.setRepeat(queue.repeat)
        when {
            queue.empty -> quiet()
            queue.entry(engine.key) != null -> engine.sync(queue.entries)
            else -> {
                val going = engine.wantsToPlay || pendingPlay != null
                val entry = queue.current ?: return
                engine.load(queue.entries, entry.key, QueueRules.startAt(entry, queue.positionS))
                if (going) playWhenRouteFree()
                entered()
            }
        }
    }

    // ── likes, speed, sleep ──

    override suspend fun like(on: Boolean): Boolean {
        val item = main { _deck.value.current?.itemId } ?: return false
        app.likes.set(item, on)
        return true
    }

    override suspend fun setSpeed(speed: Float) = main {
        // A song slowed down is for now; the pace of speech is a habit.
        if (queue.current?.music == true) songSpeed = speed.coerceIn(0.5f, 3f) else app.playbackSettings.setSpeed(speed)
        engine.setSpeed(speedNow())
        publish()
    }

    private fun speedNow(): Float = when {
        radio != null -> 1f
        queue.current?.music == true -> songSpeed
        else -> settings.speed
    }

    override suspend fun sleepIn(minutes: Int) = main { setSleep(if (minutes > 0) Sleep.At(System.currentTimeMillis() + minutes * 60_000L) else null) }
    override suspend fun sleepAtEnd(chapter: Boolean) = main {
        val entry = queue.current?.takeIf { radio == null } ?: return@main
        setSleep(if (chapter) SleepRules.endOfChapter(entry, _deck.value.positionNow()) else Sleep.EndOfTrack)
    }

    private fun setSleep(to: Sleep?) {
        sleep = to
        fader.cancel()
        applyDuck(rampMs = 0)
        plan()
        publish()
    }

    // ── volume ──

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

    /** The equaliser or the volume leveller changed in the settings. */
    fun soundChanged() { app.scope.launch(Dispatchers.Main) { engine.applyFx() } }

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
        val full = settings.volume / 100f * sleepStep().volume
        return if (ducked || externalDucks > 0) full * DUCK_FACTOR else full
    }

    private fun applyDuck(rampMs: Long? = null) {
        val low = ducked || externalDucks > 0
        val to = target()
        val ms = rampMs ?: if (low) DUCK_MS else RESTORE_MS
        ramp?.cancel()
        publish()
        if (ms <= 0) { engine.setLevel(to); return }
        val from = engine.volume
        ramp = app.scope.launch(Dispatchers.Main) {
            val steps = (ms / 20).coerceAtLeast(1)
            for (i in 1..steps) {
                engine.setLevel(from + (to - from) * i / steps)
                delay(20)
            }
        }
    }

    // ── starting and stopping the sound ──

    /**
     * Start once no voice session holds the call path. A session on a Bluetooth headset keeps it
     * on SCO (HFP, "in a call"); starting media on top of that makes the headset flip SCO→A2DP while
     * it is still in its call profile, and some (Jabra Speak2) stay in call mode and play nothing.
     * So: end the session ourselves, wait for the call path to be torn down, give the headset a
     * moment to leave the call, then play.
     */
    private fun playWhenRouteFree() {
        holdPlay()
        engine.setSpeed(speedNow())
        plan()
        if (!callPathHeld()) { engine.play(); reportNow(playing = true); return }
        engine.pause()
        pendingPlay = app.scope.launch(Dispatchers.Main) {
            Log.i(TAG, "play: waiting for the voice session to release the call path")
            if (app.session.running) app.session.stop("media playback")
            withTimeoutOrNull(ROUTE_FREE_MAX_MS) {
                while (callPathHeld()) delay(100)
                delay(ROUTE_SETTLE_MS)
            } ?: Log.w(TAG, "play: call path still held after $ROUTE_FREE_MAX_MS ms, playing anyway")
            pendingPlay = null
            engine.play()
            Log.i(TAG, "play: started after the call path was released")
            reportNow(playing = true)
            publish()
        }
    }

    private fun holdPlay() { pendingPlay?.cancel(); pendingPlay = null }

    private fun callPathHeld(): Boolean {
        if (app.session.running || app.session.state.value != SessionState.Idle) return true
        val am = app.getSystemService(AudioManager::class.java)
        if (am.mode == AudioManager.MODE_IN_COMMUNICATION) return true
        return am.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    }

    /** The radio takes over: the queue waits where it is. */
    private fun putAside() {
        if (!here) return
        reportNow(playing = false)
        queue = queue.copy(currentKey = engine.key, positionS = engine.positionS, playing = false)
        here = false
        holdPlay()
        fader.cancel()
        save()
    }

    private fun leaveRadio() {
        if (radio == null) return
        radio = null
        radioUrls = mutableListOf()
        holdPlay()
        engine.unload()
    }

    /** No more sound from this phone; the queue stays. */
    private fun quiet() {
        putAside()
        silence()
    }

    /** The same, when another device has taken the queue: it is no longer ours to describe. */
    private fun silence() {
        here = false
        radio = null
        radioUrls = mutableListOf()
        holdPlay()
        fader.cancel()
        ticker?.cancel(); ticker = null
        sleep = null
        engine.unload()
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        publish()
        save()
        followServer()
    }

    /** A controller binds [PlaybackService], which puts the session in the notification and lock screen. */
    private fun bindSession() {
        if (controller != null) return
        controller = runCatching {
            MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        }.onFailure { Log.w(TAG, "media session: ${it.message}") }.getOrNull()
    }

    // ── while it plays ──

    private fun tick() {
        ticker?.cancel()
        ticker = app.scope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(TICK_MS)
                if (!engine.isPlaying) continue
                if (sleepTick()) continue
                publish()
                val now = System.currentTimeMillis()
                if (here && now - lastReportMs >= REPORT_MS) reportNow()
                if (now - lastSaveMs >= SAVE_MS) save()
                fadeTick()
            }
        }
    }

    private fun sleepStep() = SleepRules.step(sleep, System.currentTimeMillis(), engine.key, engine.positionS, engine.durationS)

    /** True when the sleep timer has just stopped the sound. */
    private fun sleepTick(): Boolean {
        if (sleep == null) return false
        val step = sleepStep()
        if (!step.stop) { if (step.volume < 1f && ramp?.isActive != true) engine.setLevel(target()); return false }
        Log.i(TAG, "sleep timer: stopping")
        sleep = null
        fader.cancel()
        engine.pause()
        if (here) reportNow(playing = false)
        engine.setLevel(target())
        publish()
        save()
        rest()
        return true
    }

    private fun nextEntry(): QueueEntry? = queue.entry(QueueRules.nextKey(queue.entries, engine.key, queue.repeat, auto = true))

    /** How the current entry will end: straight into the next, or held so that we choose the second to start at. */
    private fun plan() {
        if (!here) return
        val next = nextEntry()
        engine.holdAtEnd(sleep == Sleep.EndOfTrack || next != null && QueueRules.startAt(next) > 0)
    }

    private fun fadeTick() {
        if (!here || sleep == Sleep.EndOfTrack || ducked || fader.busy) return
        val entry = queue.entry(engine.key)?.takeIf { it.key != faded } ?: return
        val next = nextEntry() ?: return
        val from = Crossfade.startS(entry, next, settings.crossfadeS, engine.durationS, queue.shuffle) ?: return
        val left = (from - engine.positionS) / speedNow()
        if (left > Crossfader.LEAD_S || left < -settings.crossfadeS / 2) return
        fader.prepare(entry, from)
        if (left * 1000 > TICK_MS) return
        faded = entry.key
        app.scope.launch(Dispatchers.Main) {
            delay((left * 1000).toLong().coerceAtLeast(0))
            if (engine.key == entry.key && engine.isPlaying && sleep != Sleep.EndOfTrack) fader.start(entry, settings.crossfadeS) {
                finished(entry.key)
                engine.jump(next.key, QueueRules.startAt(next))
            }
        }
    }

    /** A new entry is on. */
    private fun entered() {
        val entry = queue.entry(engine.key) ?: return
        queue = queue.copy(currentKey = entry.key)
        songSpeed = 1f
        faded = ""
        if ((sleep as? Sleep.EndOfChapter)?.key?.let { it != entry.key } == true) sleep = null
        engine.setSpeed(speedNow())
        plan()
        history.touch(
            HistoryEntry(
                HistoryEntry.KIND_MEDIA, entry.itemId, entry.title, entry.artist, entry.collection,
                logo = entry.coverUrl.takeIf { it.isNotEmpty() }?.let(app.device::absolute).orEmpty(),
                positionS = engine.positionS, durationS = entry.seconds ?: 0.0, album = entry.album,
            ),
        )
        save()
    }

    private inner class EngineEvents : PlayerEngine.Events {
        override fun onEntry(key: String, previous: String, ended: Boolean) {
            if (!here) return
            if (ended) finished(previous)
            entered()
            reportNow()
            publish()
        }

        override fun onHeld(key: String) {
            if (!here || key.isEmpty()) return
            finished(key)
            val next = QueueRules.nextKey(queue.entries, key, queue.repeat, auto = true)
            val asleep = sleep == Sleep.EndOfTrack
            if (asleep) sleep = null
            when {
                next.isEmpty() -> { queue = queue.copy(positionS = 0.0); engine.seek(0.0); quiet() }
                asleep -> { engine.pause(); engine.jump(next, QueueRules.startAt(queue.entry(next)!!)); entered(); reportNow(playing = false); publish() }
                else -> {
                    engine.jump(next, QueueRules.startAt(queue.entry(next)!!))
                    if (next == key) entered()
                    engine.play()
                }
            }
        }

        override fun onFailed(error: PlaybackException) = failed(error)

        override fun onStreamTitle(title: String) {
            val on = radio ?: return
            if (title.isNotEmpty() && !title.equals(on.name, ignoreCase = true)) { radio = on.copy(nowPlaying = title); publish() }
        }

        override fun onChange() = publish()

        override fun onSystemPause(playing: Boolean) {
            fader.cancel()
            if (here && pendingPlay == null) reportNow(playing = playing)
            save()
            if (playing) followServer() else rest()
        }
    }

    private fun failed(e: PlaybackException) {
        fader.cancel()
        if (radio != null) {
            val next = radioUrls.removeFirstOrNull()
            if (next != null) { radio?.let { engine.stream(next, it.name, it.subtext, it.logo) }; engine.play(); return }
        } else if (here && e.errorCode !in OFFLINE_ERRORS) {
            // This one cannot be played, the rest can. Without a connection none can: stay here.
            val next = QueueRules.nextKey(queue.entries, engine.key, RepeatMode.OFF, auto = false)
            if (next.isNotEmpty()) {
                val title = queue.entry(engine.key)?.title.orEmpty()
                queue = queue.copy(currentKey = next)
                engine.load(queue.entries, next, QueueRules.startAt(queue.entry(next)!!))
                playWhenRouteFree(); entered()
                error = "skipped \"$title\": it would not play"
                publish()
                return
            }
        }
        error = if (e.errorCode in OFFLINE_ERRORS) "no connection, and not on this phone" else "it would not play"
        engine.pause()
        if (here) reportNow(playing = false)
        publish()
    }

    // ── telling the server ──

    /** What is sent to the server, one at a time and in order. */
    private val outbox = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var editsOut = 0
    /** The newest state that came while our edits were still on their way. */
    private var held: QueueState? = null

    private fun me() = Holder(app.device.playerId, "this phone")

    /** @param late the edit was not made here yet: if the server cannot be asked, do it now. */
    private fun send(edit: QueueEdit, late: Boolean = false) {
        if (!server.shared) return
        val after = queue.entries
        dirty = true
        editsOut++
        outbox.trySend {
            try {
                val theirs = online { server.edit(edit.body(alias::serverKey)) }
                if (edit is QueueEdit.Replace || edit is QueueEdit.Insert) alias.learn(after, theirs.entries)
                if (--editsOut == 0) { dirty = false; adopt(theirs) }
            } catch (e: IOException) {
                editsOut--
                if (late && edit is QueueEdit.Shuffle) { queue = QueueRules.edit(queue.copy(shuffle = !edit.on), edit); settle() }
                refused(e)
            }
        }
    }

    /** Known to be cut off: do not wait for a timeout each time; the stream says when the server is back. */
    private suspend fun <T> online(ask: suspend () -> T): T = if (server.cutOff) throw IOException("offline") else ask()

    private fun claim() {
        if (!server.shared) return
        dirty = true
        editsOut++
        outbox.trySend {
            try {
                val theirs = online { server.claim(play = true) }
                if (--editsOut == 0) {
                    dirty = false
                    // Where the other device really was, if it had moved on.
                    if (here && theirs.current?.itemId == queue.entry(engine.key)?.itemId && theirs.positionS - engine.positionS > Follower.SEEK_S * 2) engine.seek(theirs.positionS)
                    adopt(theirs)
                }
            } catch (e: IOException) {
                editsOut--
                refused(e)
            }
        }
    }

    /** An order for whichever device plays. */
    private fun order(op: String, key: String = "", seconds: String = "") {
        if (!server.shared) { save(); return }
        editsOut++
        outbox.trySend {
            try {
                val theirs = online { server.control(op, alias.serverKey(key), seconds) }
                if (--editsOut == 0) adopt(theirs)
            } catch (e: IOException) {
                editsOut--
                refused(e)
            }
        }
    }

    /** The server said no (it knows better: take its queue) or did not answer (keep ours for later). */
    private suspend fun refused(e: IOException) {
        Log.i(TAG, "queue: ${e.message}")
        if ((e as? PhoneBridgeException)?.transient != false) { server.lost(); publish(); save(); return }
        dirty = false
        error = if ((e as? PhoneBridgeException)?.code == 409) "the queue changed on another device" else "Pawn refused: ${e.message?.substringAfter(": ")}"
        runCatching { server.fetch() }.onSuccess { if (editsOut == 0) adopt(it) }
    }

    /** Tell the server where this phone is; also the phone's own memory. */
    private fun reportNow(playing: Boolean = engine.wantsToPlay || pendingPlay != null) {
        if (!here) return
        val key = engine.key
        val entry = queue.entry(key) ?: return
        val at = engine.positionS
        lastReportMs = System.currentTimeMillis()
        history.progress(HistoryEntry.KIND_MEDIA, entry.itemId, at, engine.durationS)
        tell(key, entry, at, playing, finished = false)
    }

    private fun finished(key: String) {
        val entry = queue.entry(key) ?: return
        history.progress(HistoryEntry.KIND_MEDIA, entry.itemId, 0.0, entry.seconds ?: 0.0)
        // Heard to the end: next time it starts from the top.
        queue = queue.copy(entries = queue.entries.map { if (it.itemId == entry.itemId) it.copy(resumeS = 0.0) else it })
        tell(key, entry, entry.seconds ?: engine.durationS, playing = false, finished = true)
    }

    private fun tell(key: String, entry: QueueEntry, atS: Double, playing: Boolean, finished: Boolean) {
        val note = Heard(entry.itemId, atS, finished, entry.seconds, entry.title)
        if (!app.device.linked) return
        outbox.trySend {
            try {
                val shared = server.shared && !dirty && !alias.local(key)
                if (shared) {
                    if (!online { server.report(alias.serverKey(key), atS, playing, finished) } && editsOut == 0) adopt(server.fetch())
                } else {
                    online { progress(note, if (finished) "finished" else if (playing) "playing" else "paused") }
                }
                heard.remove(entry.itemId)
            } catch (e: IOException) {
                Log.d(TAG, "report: ${e.message}")
                if ((e as? PhoneBridgeException)?.transient != false) heard[entry.itemId] = note
            }
        }
    }

    private suspend fun progress(h: Heard, state: String) {
        app.device.post("/media/progress", buildJsonObject {
            put("item_id", h.itemId)
            put("position_s", h.positionS.coerceAtLeast(0.0))
            put("state", state)
            h.seconds?.takeIf { it > 0 }?.let { put("seconds", it) }
            if (h.title.isNotEmpty()) put("title", h.title.take(300))
        })
    }

    // ── hearing from the server ──

    private fun onServerState(theirs: QueueState, fresh: Boolean) {
        if (fresh) {
            catchUp()
            if (follower.me != app.device.playerId) follower = Follower(app.device.playerId)
        } else if (theirs.rev < queue.rev) return
        if (editsOut > 0) { held = theirs; return }
        if (dirty) {
            dirty = false
            // Changed here while cut off. Ours stands if it is being heard, or if nobody touched the other.
            val going = here && engine.wantsToPlay
            if (!queue.empty && (going || theirs.rev == queue.rev)) { push(going); return }
        }
        adopt(theirs)
    }

    /** Give the server this phone's queue. */
    private fun push(going: Boolean) {
        val names = queue.entries.associate { it.key to alias.fresh() }
        if (here) { engine.rekey { names[it] ?: it }; queue = queue.copy(currentKey = engine.key, positionS = engine.positionS) }
        else queue = queue.copy(currentKey = names[queue.currentKey].orEmpty())
        val mode = queue.repeat
        queue = queue.copy(entries = queue.entries.map { it.copy(key = names.getValue(it.key)) }, original = emptyList(), shuffle = false)
        send(QueueEdit.Shuffle(false))
        send(QueueEdit.Replace(queue.entries, queue.index.coerceAtLeast(0), queue.positionS, play = going))
        send(QueueEdit.Repeat(mode))
        publish()
    }

    private fun adopt(answer: QueueState) {
        val theirs = held?.takeIf { it.rev >= answer.rev && it.commandSeq >= answer.commandSeq } ?: answer
        held = null
        if (here) engine.rekey(alias::serverKey)
        val local = if (here) Local(engine.key, itemHere(), engine.positionS, engine.wantsToPlay || pendingPlay != null) else Local()
        perform(follower.follow(local, theirs, first = theirs.rev < queue.rev || !met))
        met = true
    }
    /** The server has been heard since the app started. */
    private var met = false

    private fun itemHere(): String = queue.entry(engine.key)?.itemId.orEmpty()

    private fun perform(step: Step) {
        val order = step.order
        val repeats = step.queue.repeat != queue.repeat
        val before = queue.entries
        queue = step.queue
        when (order) {
            Order.Keep -> if (here && before != queue.entries) { engine.sync(queue.entries); plan() }
            Order.Unload -> silence()
            is Order.Load -> when {
                order.play -> { leaveRadio(); queue = queue.copy(currentKey = order.key); start(order.atS) }
                here -> { engine.pause(); engine.load(queue.entries, order.key, order.atS); entered() }
                // Paused, and nothing loaded: be ready, but do not wake the player for it.
                else -> queue = queue.copy(currentKey = order.key, positionS = order.atS)
            }
            is Order.Adjust -> {
                fader.cancel()
                engine.sync(queue.entries)
                order.seekToS?.let(engine::seek)
                when (order.play) {
                    true -> playWhenRouteFree()
                    false -> { holdPlay(); engine.pause() }
                    null -> {}
                }
            }
        }
        if (repeats) { engine.setRepeat(queue.repeat); plan() }
        if (step.report) if (here) reportNow() else order("pause")
        publish()
        save()
    }

    /** Send what was heard while the server could not be reached. */
    private fun catchUp() {
        if (heard.isEmpty()) return
        val notes = heard.values.toList()
        heard.clear()
        outbox.trySend {
            for (h in notes) {
                try {
                    if (h.itemId != itemHere()) progress(h, if (h.finished) "finished" else "paused")
                } catch (e: IOException) {
                    if ((e as? PhoneBridgeException)?.transient != false) heard.putIfAbsent(h.itemId, h)
                }
            }
        }
    }

    // ── showing ──

    /** The other device that has the queue, playing or not. */
    private fun elsewhere(): Holder? = queue.holder?.takeIf { it.id != app.device.playerId && !here }
    private fun remoteName(): String = if (queue.playing && radio == null) elsewhere()?.name.orEmpty() else ""

    private var shownEntries: List<QueueEntry>? = null
    private var shownTracks: List<Track> = emptyList()

    private fun publish() {
        val on = radio
        val remote = remoteName()
        val going = when {
            on != null || here -> engine.wantsToPlay || pendingPlay != null
            else -> remote.isNotEmpty()
        }
        if (here) queue = queue.copy(currentKey = engine.key.ifEmpty { queue.currentKey }, positionS = engine.positionS, playing = going)
        val entry = queue.current
        val at = if (on != null) engine.positionS else queue.positionS
        val length = if (on != null) 0.0 else engine.durationS.takeIf { here && it > 0 } ?: entry?.seconds ?: 0.0
        val low = ducked || externalDucks > 0
        val speed = speedNow()
        if (error.isNotEmpty() && going && SystemClock.elapsedRealtime() - errorAtMs > ERROR_MS) error = ""
        val previous = _deck.value
        // While another device plays, its reports are seconds apart: keep the needle moving between them.
        val sameReport = remote.isNotEmpty() && previous.remote == remote && previous.queue.positionS == queue.positionS && previous.queue.currentKey == queue.currentKey
        _deck.value = Deck(
            queue = queue, radio = on, here = here, remote = remote, playing = going, waiting = pendingPlay != null,
            buffering = (here || on != null) && going && engine.buffering, positionS = at,
            atMs = if (sameReport) previous.atMs else SystemClock.elapsedRealtime(), durationS = length,
            bufferedS = if (here) engine.bufferedS else 0.0, speed = if (remote.isEmpty()) speed else 1f, sleep = sleep, ducked = low,
            link = server.link.value, error = error,
        )
        if (shownEntries !== queue.entries) { shownEntries = queue.entries; shownTracks = queue.entries.map { it.track() } }
        _state.value = when {
            on != null -> PlaybackState(
                PlaybackSource.RADIO, title = on.name, stationId = on.id, nowPlaying = on.nowPlaying, paused = !going, positionS = at,
                ducked = low, error = error, logo = on.logo, subtext = on.subtext, waiting = pendingPlay != null,
            )
            here || remote.isNotEmpty() -> PlaybackState(
                PlaybackSource.MEDIA, title = entry?.title.orEmpty(), artist = entry?.artist.orEmpty(), collection = entry?.collection.orEmpty(),
                index = queue.index.coerceAtLeast(0), total = queue.entries.size, paused = !going, positionS = at, durationS = length,
                ducked = low, error = error, queue = shownTracks, waiting = pendingPlay != null, bufferedS = if (here) engine.bufferedS else 0.0,
                remote = remote, shuffle = queue.shuffle, repeat = queue.repeat, speed = speed,
            )
            else -> PlaybackState(ducked = low, error = error)
        }
    }

    private fun save() {
        lastSaveMs = System.currentTimeMillis()
        val saved = SavedQueue(queue.copy(playing = false), dirty, heard.values.toList())
        app.scope.launch(Dispatchers.IO) { store.save(saved) }
    }

    // ── playing again ──

    /**
     * Play a [HistoryEntry] again: a library item from where the server says the user stopped, a
     * station through TuneIn. Returns a short error for the UI, or null when it started.
     */
    suspend fun replay(entry: HistoryEntry): String? = try {
        if (entry.radio) {
            val urls = withContext(Dispatchers.IO) { TuneIn().tune(entry.id) }
            if (urls.isEmpty()) "station unavailable" else {
                playRadio(entry.id, entry.title, urls, "", entry.logo, entry.artist)
                app.playbackSettings.saveLast(Station(entry.id, entry.title, subtext = entry.artist, logo = entry.logo))
                null
            }
        } else if (app.downloads.has(entry.id)) {
            app.downloads.items.value[entry.id]?.let { playFrom(listOf(it.track.copy(startS = entry.positionS)), 0) }
            null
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

    /**
     * The player as the media session sees it. Its buttons (notification, lock screen, headphones) go
     * through the hub, so they mean the same as the ones in the app and other devices hear of them.
     */
    fun sessionPlayer(): Player = object : ForwardingPlayer(engine.player()) {
        private fun hub(block: suspend PlaybackHub.() -> Unit) { app.scope.launch { this@PlaybackHub.block() } }
        override fun play() = hub { resume() }
        override fun pause() = hub { this.pause() }
        override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) play() else pause()
        override fun stop() = hub { this.stop() }
        override fun seekToNext() = hub { next() }
        override fun seekToNextMediaItem() = hub { next() }
        override fun seekToPrevious() = hub { prev() }
        override fun seekToPreviousMediaItem() = hub { prev() }
        override fun seekTo(positionMs: Long) = hub { this.seekTo(if (positionMs == C.TIME_UNSET) 0.0 else positionMs / 1000.0) }
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) =
            if (mediaItemIndex == currentMediaItemIndex) seekTo(positionMs) else super.seekTo(mediaItemIndex, positionMs)
        override fun seekBack() = hub { seekBy(-(PlayerEngine.BACK_MS / 1000).toInt()) }
        override fun seekForward() = hub { seekBy((PlayerEngine.FORWARD_MS / 1000).toInt()) }
    }

    // Last: everything above must exist by now.
    init {
        val saved = store.load()
        queue = saved.queue
        dirty = saved.dirty
        saved.heard.forEach { heard[it.itemId] = it }
        app.scope.launch(Dispatchers.Main) { server.link.collect { publish() } }
        app.scope.launch(Dispatchers.Main) { for (send in outbox) runCatching { send() }.onFailure { if (it is CancellationException) throw it else Log.w(TAG, "queue", it) } }
        publish()
    }

    companion object {
        private const val TAG = "PawnPlayback"
        private const val TICK_MS = 500L
        /** Longest wait for a session to let go of the call path before playing anyway. */
        private const val ROUTE_FREE_MAX_MS = 4000L
        /** After SCO is down: time for a Bluetooth headset to leave its call profile and take A2DP. */
        private const val ROUTE_SETTLE_MS = 700L
        private const val REPORT_MS = 10_000L
        private const val SAVE_MS = 15_000L
        /** How long a problem stays on screen once the sound is back. */
        private const val ERROR_MS = 6000L
        private const val REST_MS = 5 * 60_000L
        /** "Previous" later than this into a track goes back to its start. */
        private const val REWIND_S = 3.0
        /** For so long after pausing another device from here, "play" means that device. */
        private const val HUSH_MS = 30 * 60_000L
        /** 70 → ~12 on the Linux mpv scale. */
        private const val DUCK_FACTOR = 0.17f
        private const val DUCK_MS = 80L
        private const val RESTORE_MS = 300L
        private val OFFLINE_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    }
}
