package com.pawnai.assistant.speech.vad

import kotlin.math.abs

/**
 * How loud your voice is on one microphone, and the gain that brings it to a normal level for Silero.
 *
 * Silero scores a quiet voice (a phone on the table, a headset's call mic) at 0.2–0.45, under the speech
 * threshold: words count as silence and turns are cut mid-phrase. Scaled to about −6 dBFS the same audio
 * scores 0.9. The gain only goes up, is capped, and is learned from speech alone, so room noise never
 * sets it. Only the voice detector hears it; recognition and recordings get the microphone as it is.
 * A port of the Linux assistant's `pipeline/level.py`.
 */
class VoiceLevel {
    /** Learned peak of your voice, 0..1; 0 = not heard yet. */
    var voice = 0f
        private set
    /** Peaks of the last second and a bit: when words arrive that the detector missed, they are in there. */
    private val recent = ArrayDeque<Float>()

    val gain: Float get() = if (voice <= 0f) 1f else (TARGET / voice).coerceIn(1f, MAX_GAIN)

    /** Every frame, as it came from the microphone; [speech] = the detector is sure of this one. */
    fun hear(frame: ShortArray, speech: Boolean) {
        var p = 0
        for (v in frame) p = maxOf(p, abs(v.toInt()))
        val peak = p / 32768f
        recent.addLast(peak)
        if (recent.size > RECENT) recent.removeFirst()
        if (!speech || peak < SPEECH_MIN) return
        // Louder: follow within a few frames. Quieter: drift down, since word endings are softer than the voice.
        voice = if (voice <= 0f) peak else voice + (if (peak > voice) 0.2f else 0.02f) * (peak - voice)
    }

    /** The recognizer understood words the detector did not notice: the last second was your voice. */
    fun wasSpeech() {
        // The second loudest frame: one click must not set the level.
        val peak = recent.sortedDescending().getOrNull(1) ?: return
        recent.clear()
        if (peak >= SPEECH_MIN) voice = if (voice <= 0f) peak else (voice + peak) / 2
    }

    companion object {
        const val TARGET = 0.5f
        /** 24 dB. */
        const val MAX_GAIN = 15.85f
        /** Below this a "voice" is noise the recognizer happened to like. */
        const val SPEECH_MIN = 0.004f
        private const val RECENT = 32
    }
}
