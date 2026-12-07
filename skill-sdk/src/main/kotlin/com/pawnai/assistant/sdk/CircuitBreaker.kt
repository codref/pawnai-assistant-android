package com.pawnai.assistant.sdk

import java.util.concurrent.ConcurrentHashMap

/**
 * Skip a remote backend for a while after it failed, so the next turn goes straight to the next one
 * in the chain instead of waiting on a timeout again. Each [key] (a server URL, or `url#role` for one
 * role of it) trips on its own; a changed server URL is a different key. There are no background
 * probes: a tripped key is simply tried again once its time is up.
 */
class CircuitBreaker(private val now: () -> Long = System::currentTimeMillis) {
    private class Trip(val until: Long, val reason: String)
    private val trips = ConcurrentHashMap<String, Trip>()

    fun trip(key: String, why: String, forMs: Long) {
        trips[key] = Trip(now() + forMs, why)
    }

    /** Clear every trip. */
    fun reset() = trips.clear()

    fun reset(key: String) { trips.remove(key) }

    /** Why [key] is skipped right now, or null when it may be tried. */
    fun open(key: String): String? {
        val t = trips[key] ?: return null
        val left = t.until - now()
        if (left <= 0) { trips.remove(key, t); return null }
        return "${t.reason}; retrying in ${(left + 999) / 1000} s"
    }
}
