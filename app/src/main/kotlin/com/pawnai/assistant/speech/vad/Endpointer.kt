package com.pawnai.assistant.speech.vad

/**
 * Turns per-frame Silero speech probabilities into utterance boundaries.
 * Thresholds and timings follow the Linux assistant's defaults, in 40 ms frames.
 *
 * Starting takes a clear voice ([startAt]); once you are talking, a softer syllable (down to [stayAt])
 * is still speech, not a pause. After [longMs] of voice you are telling something: the pause that
 * ends it grows from [endMs] to [endLongMs], so thinking between two sentences does not cut you off.
 */
class Endpointer(
    private val startMs: Int = 120,
    private val endMs: Int = 900,
    private val endLongMs: Int = 1600,
    private val longMs: Int = 2500,
    val startAt: Float = 0.45f,
    val stayAt: Float = 0.25f,
) {
    enum class Event { NONE, SPEECH_START, SPEECH_END }

    private var run = 0
    private var silence = 0
    private var voiced = 0
    var inSpeech = false
        private set

    /** Enough was said to count as telling something. */
    val long: Boolean get() = voiced * FRAME_MS >= longMs

    fun reset() { run = 0; silence = 0; voiced = 0; inSpeech = false }

    fun push(prob: Float): Event {
        val speech = prob >= if (inSpeech) stayAt else startAt
        if (!inSpeech) {
            run = if (speech) run + 1 else 0
            if (run * FRAME_MS < startMs) return Event.NONE
            inSpeech = true
            silence = 0
            voiced += run
            return Event.SPEECH_START
        }
        if (speech) { voiced++; silence = 0 } else silence++
        if (silence * FRAME_MS < if (long) endLongMs else endMs) return Event.NONE
        inSpeech = false
        run = 0
        return Event.SPEECH_END
    }

    private companion object { const val FRAME_MS = 40 }
}
