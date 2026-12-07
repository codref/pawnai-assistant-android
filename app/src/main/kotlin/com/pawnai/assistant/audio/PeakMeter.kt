package com.pawnai.assistant.audio

/**
 * Input envelope for the HUD waveform: one linear peak (0..1) per microphone frame (40 ms → 25/s) in a
 * fixed ring, no allocation per frame. The waveform reads it on every display frame and uses
 * [lastPushNanos] to slide smoothly between peaks.
 */
class PeakMeter(capacity: Int = 256, private val nanoTime: () -> Long = System::nanoTime) {
    private val ring = FloatArray(capacity)
    private var head = 0
    /** Peaks pushed since creation (or [reset]). */
    @Volatile var total = 0L
        private set
    /** [System.nanoTime] of the newest peak; 0 = none yet. */
    @Volatile var lastPushNanos = 0L
        private set

    fun push(frame: ShortArray) {
        var peak = 0
        for (s in frame) {
            val a = if (s < 0) -s.toInt() else s.toInt()
            if (a > peak) peak = a
        }
        add(peak / 32768f)
    }

    fun add(peak: Float) {
        synchronized(ring) {
            ring[head] = peak
            head = (head + 1) % ring.size
            total++
        }
        lastPushNanos = nanoTime()
    }

    /** The newest [into].size peaks, oldest first; slots before the first peak are -1. */
    fun copyLast(into: FloatArray) {
        synchronized(ring) {
            val n = into.size
            val have = minOf(total, ring.size.toLong()).toInt()
            for (i in 0 until n) {
                val back = n - i // 1 = newest
                into[i] = if (back > have) -1f else ring[(head - back + ring.size * 2) % ring.size]
            }
        }
    }

    fun reset() {
        synchronized(ring) { ring.fill(0f); head = 0; total = 0 }
        lastPushNanos = 0
    }
}
