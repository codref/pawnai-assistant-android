package com.pawnai.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Speaker mode route (see docs/SPIKE-RESULTS.md): communication mode on the loudspeaker, so the
 * platform echo canceller removes our own voice from the mic and barge-in works. Holding focus
 * ducks/pauses other apps' audio while a session is open.
 */
class SpeakerRoute(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var previousMode = AudioManager.MODE_NORMAL
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    var active = false
        private set

    fun enter() {
        if (active) return
        previousMode = am.mode
        am.requestAudioFocus(focus)
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?.let { am.setCommunicationDevice(it) }
        active = true
    }

    fun exit() {
        if (!active) return
        am.clearCommunicationDevice()
        am.mode = previousMode
        am.abandonAudioFocusRequest(focus)
        active = false
    }

    companion object {
        /** Playback attributes that go through the echo-cancelled call path. */
        val attributes: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
