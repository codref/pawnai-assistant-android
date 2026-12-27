package com.pawnai.assistant.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** When one song may melt into the next, and how loud each is meanwhile. */
object Crossfade {
    const val MAX_S = 12

    /**
     * The second at which [current] hands over to [next], or null for a plain (gapless) change. Music
     * only: spoken words must be heard to the end, and an album in its own order keeps its own joins.
     */
    fun startS(current: QueueEntry?, next: QueueEntry?, seconds: Int, durationS: Double, shuffle: Boolean): Double? {
        if (seconds <= 0 || current == null || next == null || !current.music || !next.music) return null
        if (current.key == next.key || !next.audio) return null
        if (!shuffle && current.album.isNotEmpty() && current.album == next.album) return null
        if (durationS < seconds * 2 + 10) return null
        val other = next.seconds
        if (other != null && other < seconds * 2) return null
        return durationS - seconds
    }

    /** Equal power, so the sum does not dip in the middle. [t] from 0 to 1. */
    fun fadeOut(t: Float): Float = cos(t.coerceIn(0f, 1f) * PI / 2).toFloat()
    fun fadeIn(t: Float): Float = sin(t.coerceIn(0f, 1f) * PI / 2).toFloat()
}
