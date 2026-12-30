package com.pawnai.reader.audio

import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.pawnai.reader.AppModel
import com.pawnai.reader.core.Item
import com.pawnai.reader.core.Store
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The narration that plays, as the screens see it. */
class Narrator(private val app: Context, private val model: AppModel) {
    var item by mutableStateOf("")
        private set
    var playing by mutableStateOf(false)
        private set
    /** Seconds; moves in steps, as the panel does. */
    var position by mutableFloatStateOf(0f)
        private set
    var length by mutableFloatStateOf(0f)
        private set

    private var player: MediaController? = null
    /** A position the locked vault could not take yet. */
    private var unsaved: Triple<String, Double, String>? = null

    init {
        model.scope.launch {
            while (isActive) {
                delay(5_000)
                if (playing) { refresh(); save("playing") }
            }
        }
    }

    fun play(it: Item) {
        val o = model.vault.opened ?: return
        model.scope.launch {
            val name = model.read { v -> v.store.files(it.id)[Store.AUDIO] } ?: return@launch
            Speech.files = o.files
            connect { p ->
                // The lock screen and the notification say nothing about what is being read.
                val meta = MediaMetadata.Builder().setTitle("Narration").build()
                val start = if (it.playPosition > it.audioSeconds - 5) 0.0 else it.playPosition
                p.setMediaItem(MediaItem.Builder().setUri(Speech.uri(it.id, name)).setMediaId(it.id).setMediaMetadata(meta).build(), (start * 1000).toLong())
                p.setPlaybackSpeed(model.prefs.speed)
                p.prepare()
                p.play()
                item = it.id
                length = it.audioSeconds.toFloat()
                position = start.toFloat()
            }
        }
    }

    fun toggle() {
        val p = player ?: return
        when {
            p.isPlaying -> p.pause()
            // Stopped or failed: from the vault again, at the saved place.
            p.playbackState == Player.STATE_IDLE -> model.scope.launch { model.read { it.store.item(item) }?.let(::play) }
            else -> { if (p.playbackState == Player.STATE_ENDED) p.seekTo(0); p.play() }
        }
    }
    fun skip(seconds: Int) { player?.run { seekTo((currentPosition + seconds * 1000L).coerceAtLeast(0)); refresh() } }
    fun seek(part: Float) { player?.run { seekTo((part * length * 1000).toLong()); refresh() } }
    fun speed(v: Float) { model.change(model.prefs.copy(speed = v)); player?.setPlaybackSpeed(v) }

    fun stop() {
        if (playing) save("paused")
        player?.run { stop(); clearMediaItems() }
        item = ""
    }

    /** A locked vault keeps no key for audio that is not playing. */
    fun vaultLocking() { if (item.isNotEmpty() && !playing) stop() }

    fun vaultOpened() {
        unsaved?.let { (id, at, state) -> model.write { it.store.setPlayPos(id, at, state) } }
        unsaved = null
    }

    private fun refresh() {
        val p = player ?: return
        position = p.currentPosition / 1000f
        if (p.duration > 0) length = p.duration / 1000f
    }

    private fun save(state: String) {
        val id = item.ifEmpty { return }
        val at = if (state == "ended") 0.0 else position.toDouble()
        if (model.vault.opened != null) model.write(refresh = false) { it.store.setPlayPos(id, at, state) } else unsaved = Triple(id, at, state)
    }

    private fun connect(then: (MediaController) -> Unit) {
        player?.let { if (it.isConnected) return then(it) }
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlayerService::class.java))).buildAsync()
        f.addListener({
            runCatching { f.get() }.onSuccess { c ->
                player = c
                c.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(on: Boolean) {
                        playing = on
                        refresh()
                        if (on) return
                        val ended = c.playbackState == Player.STATE_ENDED
                        save(if (ended) "ended" else "paused")
                        if (ended && model.vault.opened == null) stop()
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) { model.toast = "The narration could not be played." }
                })
                then(c)
            }.onFailure { model.toast = "The player did not start." }
        }, app.mainExecutor)
    }
}
