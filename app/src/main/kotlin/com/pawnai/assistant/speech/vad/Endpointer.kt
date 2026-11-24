package com.pawnai.assistant.speech.vad

/**
 * Turns per-frame Silero speech probabilities into utterance boundaries.
 * Timings follow the Linux assistant's defaults, in 40 ms frames.
 */
class Endpointer(
    private val startMs: Int = 120,
    private val endSilenceMs: Int = 900,
    private val maxUtteranceMs: Int = 15_000,
    private val threshold: Float = 0.4f,
) {
    enum class Event { NONE, SPEECH_START, SPEECH_END, MAX_LENGTH }

    private val frameMs = 40
    private var speechRun = 0
    private var silenceRun = 0
    var inSpeech = false
        private set
    private var speechMs = 0

    fun reset() { speechRun = 0; silenceRun = 0; inSpeech = false; speechMs = 0 }

    fun push(prob: Float): Event {
        val speech = prob >= threshold
        if (!inSpeech) {
            speechRun = if (speech) speechRun + 1 else 0
            if (speechRun * frameMs >= startMs) { inSpeech = true; silenceRun = 0; speechMs = speechRun * frameMs; return Event.SPEECH_START }
            return Event.NONE
        }
        speechMs += frameMs
        silenceRun = if (speech) 0 else silenceRun + 1
        if (silenceRun * frameMs >= endSilenceMs) { inSpeech = false; speechRun = 0; return Event.SPEECH_END }
        if (speechMs >= maxUtteranceMs) { inSpeech = false; speechRun = 0; return Event.MAX_LENGTH }
        return Event.NONE
    }
}
