package com.pawnai.assistant.phonebridge

/**
 * The last [capacity] samples of 16 kHz mic audio, so the ~2 s that triggered a wake can be kept as a
 * training clip. Fed from the wake thread, read once per wake: not thread-safe on purpose, the
 * caller snapshots on the same thread.
 */
class WakeRing(val capacity: Int = 32_000) {
    private val buf = ShortArray(capacity)
    private var pos = 0
    private var filled = 0

    fun add(chunk: ShortArray, n: Int = chunk.size) {
        for (i in 0 until n) {
            buf[pos] = chunk[i]
            pos = (pos + 1) % capacity
        }
        filled = minOf(capacity, filled + n)
    }

    /** Oldest → newest copy of what is buffered. */
    fun snapshot(): ShortArray {
        val out = ShortArray(filled)
        val start = (pos - filled + capacity) % capacity
        for (i in 0 until filled) out[i] = buf[(start + i) % capacity]
        return out
    }

    fun clear() { pos = 0; filled = 0 }
}
