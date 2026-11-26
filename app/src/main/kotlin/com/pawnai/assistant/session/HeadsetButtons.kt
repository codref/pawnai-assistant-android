package com.pawnai.assistant.session

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent

/**
 * Headset button during a conversation, through a MediaSession that claims media buttons:
 * - one press: stop Pawn talking, or start listening right away (push-to-talk);
 * - double press or long press: end the session.
 *
 * Android delivers media buttons to the session that played audio most recently, so this works with
 * wired and A2DP headsets. While Bluetooth runs on the call path (SCO), some headsets send their
 * button as a call command instead, which apps cannot see.
 */
class HeadsetButtons(context: Context, private val onButton: (SessionButton) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val session = MediaSession(context, "pawn-conversation")
    private var presses = 0
    private var longHandled = false
    private val single = Runnable {
        val n = presses
        presses = 0
        onButton(if (n >= 2) SessionButton.END else SessionButton.TAP)
    }

    fun open() = main.post {
        session.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                val e = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                if (e.keyCode !in KEYS) return false
                when (e.action) {
                    KeyEvent.ACTION_DOWN -> if (e.repeatCount == 0) longHandled = false
                        else if (!longHandled && e.repeatCount >= 3) { // held ~0.5 s
                            longHandled = true; presses = 0; main.removeCallbacks(single)
                            onButton(SessionButton.END)
                        }
                    KeyEvent.ACTION_UP -> if (!longHandled) {
                        presses++
                        main.removeCallbacks(single)
                        main.postDelayed(single, DOUBLE_PRESS_MS)
                    }
                }
                Log.d("PawnButtons", "key ${KeyEvent.keyCodeToString(e.keyCode)} action ${e.action} repeat ${e.repeatCount}")
                return true
            }
            // Some stacks send play/pause commands instead of raw keys.
            override fun onPlay() { onButton(SessionButton.TAP) }
            override fun onPause() { onButton(SessionButton.TAP) }
        }, main)
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .build(),
        )
        session.isActive = true
    }

    /** Off while a phone call owns the headset button; on again afterwards. */
    fun active(on: Boolean) = main.post { session.isActive = on }

    fun close() = main.post {
        main.removeCallbacks(single)
        session.isActive = false
        session.release()
    }

    companion object {
        private const val DOUBLE_PRESS_MS = 350L
        private val KEYS = setOf(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE)
    }
}
