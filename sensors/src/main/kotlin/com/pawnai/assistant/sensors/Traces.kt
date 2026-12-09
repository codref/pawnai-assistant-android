package com.pawnai.assistant.sensors

import kotlin.math.roundToLong

/**
 * One window of the sensor log in summary form: what goes to pawn-server instead of every raw row.
 * [path] = up to [Traces.MAX_PATH] good fixes (first and last kept), rounded to 5 decimals (~1 m).
 */
data class TraceWindow(
    val start: Long,
    val end: Long,
    val samples: Int,
    val motionMs: Map<Motion, Long>,
    val distanceM: Double,
    val steps: Long?,
    val path: List<Pair<Double, Double>>,
    val accuracyM: Float?,
    val pressureHpa: Float?,
    val tempC: Float?,
    val batteryTempC: Float?,
)

object Traces {
    const val WINDOW_MS = 15 * 60_000L
    const val MAX_PATH = 24

    /** The start of the window [ts] falls in (windows are aligned to the epoch, so to the quarter hour). */
    fun windowStart(ts: Long): Long = ts - Math.floorMod(ts, WINDOW_MS)

    /**
     * Summarise [rows] (the samples in [start, end)). [before] = the last sample before the window, so the
     * steps and the time between it and the first row count too. Null when the window has no rows.
     */
    fun summarize(rows: List<Sample>, start: Long, end: Long = start + WINDOW_MS, before: Sample? = null): TraceWindow? {
        val inside = rows.filter { it.ts in start until end }.sortedBy { it.ts }
        if (inside.isEmpty()) return null

        // Time per motion: each row holds until the next one (or the window end), capped like the analytics.
        val motion = HashMap<Motion, Long>()
        before?.takeIf { start - it.ts <= Analytics.MAX_GAP_MS }?.let { b ->
            val lead = inside.first().ts - start
            if (lead > 0) motion.merge(b.motion, lead, Long::plus)
        }
        inside.forEachIndexed { i, s ->
            val next = inside.getOrNull(i + 1)?.ts ?: end
            motion.merge(s.motion, (next - s.ts).coerceIn(0, Analytics.MAX_GAP_MS), Long::plus)
        }

        val withBefore = listOfNotNull(before) + inside
        val distance = Analytics.insights(withBefore, start, end).distanceM

        var steps: Long? = null
        var last = before?.steps
        for (s in inside) {
            val cur = s.steps ?: continue
            if (steps == null) steps = 0
            last?.let { prev -> (cur - prev).takeIf { it in 1..50_000 }?.let { steps = steps!! + it } }
            last = cur
        }

        val fixes = inside.filter { it.hasFix && (it.accuracyM ?: 0f) <= Analytics.MAX_ACCURACY_M }
        val path = thin(fixes, MAX_PATH).map { round5(it.lat!!) to round5(it.lon!!) }
        val acc = fixes.mapNotNull { it.accuracyM }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

        fun avg(f: (Sample) -> Float?) = inside.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()?.toFloat()
        return TraceWindow(
            start, end, inside.size, motion, distance, steps, path, acc,
            avg { it.pressureHpa }, avg { it.tempC }, avg { it.batteryTempC },
        )
    }

    /** At most [max] items, evenly spaced, always keeping the first and the last. */
    fun <T> thin(items: List<T>, max: Int): List<T> {
        if (items.size <= max) return items
        return (0 until max).map { i -> items[(i.toLong() * (items.size - 1) / (max - 1)).toInt()] }
    }

    private fun round5(v: Double) = (v * 100_000).roundToLong() / 100_000.0
}
