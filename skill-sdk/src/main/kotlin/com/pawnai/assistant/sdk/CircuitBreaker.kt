package com.pawnai.assistant.sdk

/**
 * Skip a remote backend for a while after it failed, so the next turn goes straight to the next one
 * in the chain instead of waiting on a timeout again. Keyed by [key] (the server URL): changing the
 * server clears it. Thread-safe enough for one-turn-at-a-time use.
 */
class CircuitBreaker(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile private var downUntil = 0L
    @Volatile private var downKey = ""
    @Volatile private var reason = ""

    fun trip(key: String, why: String, forMs: Long) {
        downKey = key; reason = why; downUntil = now() + forMs
    }

    fun reset() { downUntil = 0L }

    /** Why [key] is skipped right now, or null when it may be tried. */
    fun open(key: String): String? {
        val left = downUntil - now()
        return if (left > 0 && key == downKey) "$reason; retrying in ${left / 1000 + 1} s" else null
    }
}
