package com.pawnai.assistant.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.pawnai.assistant.player.Crossfade
import com.pawnai.assistant.player.QueueEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Melts one song into the next. The end of the old song moves to a second, short-lived player, so the
 * main one (the media session's) is free to start the next song at once. If anything is late, the
 * change is a plain one. Main thread only.
 */
@OptIn(UnstableApi::class)
class Crossfader(private val engine: PlayerEngine, private val scope: CoroutineScope) {
    private var tail: ExoPlayer? = null
    private var ready = ""
    private var job: Job? = null

    val busy: Boolean get() = job?.isActive == true

    /** Get the end of [entry] ready, from [atS]. */
    fun prepare(entry: QueueEntry, atS: Double) {
        if (ready == entry.key || busy) return
        ready = entry.key
        val p = tail ?: engine.spare().also { tail = it }
        p.volume = 0f
        p.playWhenReady = false
        p.setMediaItem(MediaItem.fromUri(MediaLinks.uri(entry.itemId)), ((atS + START_S) * 1000).toLong())
        p.prepare()
    }

    /** Now: [handOver] moves the main player to the next song. */
    fun start(entry: QueueEntry, seconds: Int, handOver: () -> Unit) {
        val old = tail?.takeIf { ready == entry.key } ?: return
        if (busy) return
        job = scope.launch(Dispatchers.Main) {
            try {
                old.play()
                val from = old.currentPosition
                if (withTimeoutOrNull(LATE_MS) { while (!old.isPlaying || old.currentPosition == from) delay(10); true } == null) {
                    Log.i(TAG, "crossfade: the tail was late, plain change")
                    return@launch
                }
                for (i in 1..SWAP_STEPS) {
                    val t = i / SWAP_STEPS.toFloat()
                    old.volume = engine.volume * Crossfade.fadeIn(t)
                    engine.fade = Crossfade.fadeOut(t)
                    delay(STEP_MS)
                }
                engine.fade = 0f
                handOver()
                withTimeoutOrNull(LATE_MS * 4) { while (!engine.isPlaying) delay(20) }
                val steps = (seconds * 1000 / STEP_MS).toInt()
                for (i in 1..steps) {
                    val t = i / steps.toFloat()
                    engine.fade = Crossfade.fadeIn(t)
                    old.volume = engine.volume * Crossfade.fadeOut(t)
                    delay(STEP_MS)
                }
            } finally {
                engine.fade = 1f
                drop()
            }
        }
    }

    /** Paused, skipped, stopped: no more melting. */
    fun cancel() {
        job?.cancel(); job = null
        engine.fade = 1f
        drop()
    }

    private fun drop() {
        ready = ""
        tail?.let { it.stop(); it.release() }
        tail = null
    }

    companion object {
        private const val TAG = "PawnPlayback"
        /** Have the tail ready this long before it is needed. */
        const val LEAD_S = 12.0
        /** What starting a player takes, so the two do not say the same bar twice. */
        private const val START_S = 0.12
        private const val LATE_MS = 700L
        private const val STEP_MS = 20L
        private const val SWAP_STEPS = 4
    }
}
