package com.pawnai.assistant.player

/** When to stop by itself. */
sealed interface Sleep {
    /** At a time of day (epoch ms). */
    data class At(val atMs: Long) : Sleep
    data object EndOfTrack : Sleep
    /** When [key] reaches [atS] (the end of a chapter). */
    data class EndOfChapter(val key: String, val atS: Double) : Sleep
}

/** What the sleep timer wants now: how loud (it fades out), and whether to stop. */
data class SleepStep(val volume: Float, val stop: Boolean)

object SleepRules {
    const val FADE_S = 12.0

    /** The end of the chapter [positionS] is in; the end of the track when it is the last one or there are none. */
    fun endOfChapter(entry: QueueEntry, positionS: Double): Sleep =
        entry.chapters.firstOrNull { it.startS > positionS + 1 }?.let { Sleep.EndOfChapter(entry.key, it.startS) } ?: Sleep.EndOfTrack

    fun step(sleep: Sleep?, nowMs: Long, key: String, positionS: Double, durationS: Double): SleepStep {
        val left = when (sleep) {
            null -> return SleepStep(1f, false)
            is Sleep.At -> (sleep.atMs - nowMs) / 1000.0
            // Another track started: the chapter is over.
            is Sleep.EndOfChapter -> if (key != sleep.key) 0.0 else sleep.atS - positionS
            // The player itself stops at the end; nothing to fade.
            Sleep.EndOfTrack -> return SleepStep(1f, false)
        }
        if (left <= 0) return SleepStep(0f, true)
        return SleepStep((left / FADE_S).coerceIn(0.0, 1.0).toFloat(), false)
    }
}
