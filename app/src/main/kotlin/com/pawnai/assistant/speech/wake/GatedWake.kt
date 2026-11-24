package com.pawnai.assistant.speech.wake

import android.content.Context
import com.pawnai.assistant.speech.vad.SileroVad
import java.io.Closeable
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Always-on "hey pawn" at affordable CPU (SPIKE-RESULTS: 8% vs 60% of a core, same detections):
 * loudness pre-check (> noise floor + 6 dB) → Silero VAD → openWakeWord, with a 1.5 s hangover
 * and the last 320 ms replayed when the gate opens so the start of "hey" is never lost.
 * Feed 1280-sample (80 ms) chunks of 16 kHz PCM16.
 */
class GatedWake(context: Context, private val threshold: Float = 0.75f) : Closeable {
    private val detector = WakeWordDetector(context)
    private val vad = SileroVad(context)
    private val backlog = ArrayDeque<ShortArray>()
    private var floor = -60.0
    private var openUntil = 0L
    private var lastHit = 0L

    fun reset() {
        detector.reset(); vad.reset(); backlog.clear(); openUntil = 0
    }

    /** Returns the wake score when it crosses the threshold (debounced 2 s), else null. */
    fun accept(chunk: ShortArray, now: Long = System.currentTimeMillis()): Float? {
        val db = dbfs(chunk)
        floor = if (db < floor) db else floor + 0.05
        val wasOpen = now <= openUntil
        if (db > floor + 6 && vad.prob(chunk) > 0.5f) {
            if (!wasOpen) {
                var best = 0f
                while (backlog.isNotEmpty()) best = maxOf(best, detector.accept(backlog.removeFirst()) ?: 0f)
                if (hit(best, now)) return best
            }
            openUntil = now + 1500
        }
        if (now > openUntil) {
            backlog.addLast(chunk.copyOf()); if (backlog.size > 4) backlog.removeFirst()
            return null
        }
        val score = detector.accept(chunk) ?: return null
        return if (hit(score, now)) score else null
    }

    private fun hit(score: Float, now: Long): Boolean {
        if (score < threshold || now - lastHit < 2000) return false
        lastHit = now
        return true
    }

    private fun dbfs(f: ShortArray): Double {
        var sum = 0.0
        for (v in f) { val x = v / 32768.0; sum += x * x }
        val rms = sqrt(sum / f.size)
        return if (rms < 1e-6) -120.0 else 20 * log10(rms)
    }

    override fun close() { detector.close(); vad.close() }
}
