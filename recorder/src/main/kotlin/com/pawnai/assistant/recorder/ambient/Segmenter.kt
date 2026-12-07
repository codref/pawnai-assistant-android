package com.pawnai.assistant.recorder.ambient

/** VAD / coherence-check rate (Silero, edge ASR) and the 40 ms Silero frame. */
const val AMBIENT_RATE = 16_000
const val AMBIENT_FRAME = 640
const val FRAME_S = AMBIENT_FRAME.toDouble() / AMBIENT_RATE

/** pawnai-recorder's `AmbientSettings`, same defaults. */
data class AmbientSettings(
    val vadThreshold: Float = 0.45f,
    val openSpeechS: Double = 8.0,
    val openWindowS: Double = 30.0,
    val preRollS: Double = 10.0,
    val closeGapS: Double = 120.0,
    val tailKeepS: Double = 2.0,
    val maxDurationS: Double = 3 * 3600.0,
    /** Speech seconds before the coherence check. */
    val checkAfterS: Double = 90.0,
    /** Audio handed to the checker. */
    val checkMaxAudioS: Double = 180.0,
    /** Closed before the check with less speech = rejected, no check. */
    val minCloseSpeechS: Double = 20.0,
    /** 0 = the recorder's chunk size (same chunks as a manual take). */
    val chunkS: Double = 0.0,
    val retentionDays: Double = 3.0,
    val namePrefix: String = "amb",
    /** pawn-server model for the coherence check; "" = its background model. */
    val checkModel: String = "",
)

/** What a frame did: open a candidate, add audio, ask for the coherence check, close. */
sealed interface SegEvent {
    data object Open : SegEvent
    class Audio(val pcm: ShortArray) : SegEvent
    data object Check : SegEvent
    data class Close(val reason: String) : SegEvent
}

/**
 * Frame-driven VAD grouping, a port of pawnai-recorder's `Segmenter`. Pure: no I/O, no clock (frames
 * are the clock).
 *
 * - A candidate opens once [AmbientSettings.openSpeechS] of speech falls inside the last
 *   [AmbientSettings.openWindowS]; the [AmbientSettings.preRollS] before it is kept.
 * - It closes after [AmbientSettings.closeGapS] of silence or at [AmbientSettings.maxDurationS];
 *   trailing silence is trimmed to [AmbientSettings.tailKeepS].
 * - After [AmbientSettings.checkAfterS] of speech it asks for the coherence check, once.
 */
class Segmenter(private val s: AmbientSettings, private val rate: Int = AMBIENT_RATE) {
    private val preMax = maxOf(1, (s.preRollS / FRAME_S).toInt())
    private val windowMax = maxOf(1, (s.openWindowS / FRAME_S).toInt())
    private val pre = ArrayDeque<ShortArray>()
    private val window = ArrayDeque<Boolean>()
    private var windowSpeech = 0
    var open = false
        private set
    var speechS = 0.0
        private set
    var durationS = 0.0
        private set
    private var silence = mutableListOf<ShortArray>()
    private var checked = false

    fun reset() {
        pre.clear(); window.clear(); windowSpeech = 0
        open = false; speechS = 0.0; durationS = 0.0
        silence = mutableListOf(); checked = false
    }

    fun feed(frame: ShortArray, speech: Boolean): List<SegEvent> = if (!open) feedIdle(frame, speech) else feedOpen(frame, speech)

    /** Force-close an open candidate (manual take, shutdown). */
    fun close(reason: String): List<SegEvent> = if (!open) emptyList() else doClose(reason)

    private fun feedIdle(frame: ShortArray, speech: Boolean): List<SegEvent> {
        if (window.size == windowMax) { if (window.removeFirst()) windowSpeech -= 1 }
        window.addLast(speech)
        if (speech) windowSpeech += 1
        if (pre.size == preMax) pre.removeFirst()
        pre.addLast(frame)
        if (windowSpeech * FRAME_S < s.openSpeechS) return emptyList()
        open = true
        checked = false
        val audio = concat(pre)
        durationS = audio.size.toDouble() / rate
        speechS = windowSpeech * FRAME_S
        pre.clear(); window.clear(); windowSpeech = 0
        return listOf(SegEvent.Open, SegEvent.Audio(audio))
    }

    private fun feedOpen(frame: ShortArray, speech: Boolean): List<SegEvent> {
        val out = mutableListOf<SegEvent>()
        durationS += FRAME_S
        if (speech) {
            speechS += FRAME_S
            if (silence.isNotEmpty()) {
                out += SegEvent.Audio(concat(silence + listOf(frame)))
                silence = mutableListOf()
            } else {
                out += SegEvent.Audio(frame)
            }
            if (!checked && speechS >= s.checkAfterS) {
                checked = true
                out += SegEvent.Check
            }
        } else {
            silence += frame
            if (silence.size * FRAME_S >= s.closeGapS) return out + doClose("silence")
        }
        if (durationS >= s.maxDurationS) out += doClose("max_duration")
        return out
    }

    private fun doClose(reason: String): List<SegEvent> {
        val out = mutableListOf<SegEvent>()
        val keep = (s.tailKeepS / FRAME_S).toInt()
        if (silence.isNotEmpty() && keep > 0) out += SegEvent.Audio(concat(silence.take(keep)))
        out += SegEvent.Close(reason)
        open = false
        silence = mutableListOf()
        pre.clear(); window.clear(); windowSpeech = 0
        return out
    }

    companion object {
        fun concat(parts: Collection<ShortArray>): ShortArray {
            val out = ShortArray(parts.sumOf { it.size })
            var off = 0
            for (p in parts) { System.arraycopy(p, 0, out, off, p.size); off += p.size }
            return out
        }
    }
}
