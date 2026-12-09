package com.pawnai.assistant.sensors

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.floor

/** A stay at one place: arrival, departure, and which [Place] it belongs to. */
data class Visit(val placeId: Int, val lat: Double, val lon: Double, val arrive: Long, val leave: Long) {
    val dwellMs: Long get() = leave - arrive
}

/**
 * A place the user keeps coming back to (stays merged within [Analytics.PLACE_MERGE_M]). [id] is the
 * rank by total dwell (0 = most time). [usualArrivalMin] = median arrival, minutes after midnight.
 * [nightMs] = dwell between midnight and 06:00, which picks out home.
 */
data class Place(
    val id: Int,
    val lat: Double,
    val lon: Double,
    val dwellMs: Long,
    val visits: Int,
    val usualArrivalMin: Int?,
    val nightMs: Long,
)

/** One heatmap cell (its centre) and the time spent in it. */
data class HeatCell(val lat: Double, val lon: Double, val weightMs: Long)

data class DayTotals(val day: LocalDate, val distanceM: Double, val steps: Long, val walkingMs: Long, val vehicleMs: Long)

/** Everything the Insights page and `places.stats` show for one time range. */
class Insights(
    val from: Long,
    val to: Long,
    val samples: Int,
    val fixes: Int,
    val distanceM: Double,
    val steps: Long,
    /** Time per motion state (time between rows, each gap capped at [Analytics.MAX_GAP_MS]). */
    val motionMs: Map<Motion, Long>,
    val places: List<Place>,
    val visits: List<Visit>,
    val home: Place?,
    val heat: List<HeatCell>,
    val heatCellM: Double,
    /** [weekday 0 = Monday][hour]: milliseconds walking or in a vehicle. */
    val moving: Array<LongArray>,
    /** [weekday][hour]: milliseconds away from [home]; null when there is no home yet. */
    val away: Array<LongArray>?,
    val days: List<DayTotals>,
) {
    val walkingMs: Long get() = motionMs[Motion.WALKING] ?: 0
    val vehicleMs: Long get() = motionMs[Motion.VEHICLE] ?: 0
    val loggedMs: Long get() = motionMs.values.sum()
}

/**
 * Turns the raw sensor log into habits: where time goes (stay points → places, a dwell-weighted
 * heatmap), when the user moves (hour × weekday), and daily distance / steps. Pure and deterministic,
 * so it runs in unit tests on synthetic traces.
 */
object Analytics {
    /** Longest gap between rows still counted as time spent (the heartbeat is 10 minutes). */
    const val MAX_GAP_MS = 15 * 60_000L
    /** Fixes less accurate than this are ignored (the last good position is kept instead). */
    const val MAX_ACCURACY_M = 100f
    /** A fix that would need more than this speed from the previous one is a glitch. */
    const val MAX_SPEED_MPS = 70.0
    const val STAY_RADIUS_M = 100.0
    const val STAY_MIN_MS = 10 * 60_000L
    const val PLACE_MERGE_M = 150.0
    private const val MAX_STEP_DELTA = 50_000L
    private const val MIN_HOME_NIGHT_MS = 2 * 3_600_000L

    private class Point(val ts: Long, val lat: Double?, val lon: Double?, val acc: Float, val motion: Motion, val real: Boolean)

    fun insights(
        rows: List<Sample>,
        from: Long,
        to: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        cellM: Double = 150.0,
    ): Insights {
        val samples = rows.sortedBy { it.ts }
        val track = track(samples)
        val n = track.size

        val motionMs = HashMap<Motion, Long>()
        val moving = Array(7) { LongArray(24) }
        val dayAcc = LinkedHashMap<LocalDate, DoubleArray>() // distance, steps, walking, vehicle
        fun day(ts: Long) = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
        fun acc(ts: Long) = dayAcc.getOrPut(day(ts)) { DoubleArray(4) }

        val lat0 = track.firstOrNull { it.lat != null }?.lat ?: 0.0
        val dLat = cellM / 111_320.0
        val dLon = cellM / (111_320.0 * cos(Math.toRadians(lat0)).coerceAtLeast(0.01))
        val heat = HashMap<Long, Long>()
        fun cellKey(lat: Double, lon: Double) = (floor(lat / dLat).toLong() shl 32) or (floor(lon / dLon).toLong() and 0xffffffffL)

        var distance = 0.0
        var steps = 0L
        var lastReal: Point? = null
        var lastSteps: Long? = null

        for (i in 0 until n) {
            val p = track[i]
            val dt = if (i + 1 < n) (track[i + 1].ts - p.ts).coerceIn(0, MAX_GAP_MS) else 0L
            motionMs.merge(p.motion, dt, Long::plus)
            val t = Instant.ofEpochMilli(p.ts).atZone(zone)
            if (p.motion == Motion.WALKING || p.motion == Motion.VEHICLE) moving[t.dayOfWeek.value - 1][t.hour] += dt
            val a = acc(p.ts)
            if (p.motion == Motion.WALKING) a[2] += dt.toDouble()
            if (p.motion == Motion.VEHICLE) a[3] += dt.toDouble()
            if (p.lat != null && p.lon != null && dt > 0) heat.merge(cellKey(p.lat, p.lon), dt, Long::plus)

            if (p.real) {
                lastReal?.let { q ->
                    val d = Geo.distanceM(q.lat!!, q.lon!!, p.lat!!, p.lon!!)
                    val moved = p.motion == Motion.WALKING || p.motion == Motion.VEHICLE ||
                        q.motion == Motion.WALKING || q.motion == Motion.VEHICLE
                    // Standing still, the fix wanders by its accuracy: count only clear moves.
                    if (moved || d > q.acc + p.acc) { distance += d; a[0] += d }
                }
                lastReal = p
            }
        }
        for (s in samples) {
            val cur = s.steps ?: continue
            lastSteps?.let { prev ->
                val delta = cur - prev
                if (delta in 1..MAX_STEP_DELTA) { steps += delta; acc(s.ts)[1] += delta.toDouble() }
            }
            lastSteps = cur
        }

        val stays = stays(track)
        val (places, visits) = places(stays, zone)
        val home = places.filter { it.nightMs >= MIN_HOME_NIGHT_MS }.maxByOrNull { it.nightMs }

        val away = home?.let { h ->
            val m = Array(7) { LongArray(24) }
            for (i in 0 until n) {
                val p = track[i]
                if (p.lat == null || p.lon == null) continue
                val dt = if (i + 1 < n) (track[i + 1].ts - p.ts).coerceIn(0, MAX_GAP_MS) else 0L
                if (Geo.distanceM(p.lat, p.lon, h.lat, h.lon) > PLACE_MERGE_M) {
                    val t = Instant.ofEpochMilli(p.ts).atZone(zone)
                    m[t.dayOfWeek.value - 1][t.hour] += dt
                }
            }
            m
        }

        // Every day of the range, zeros included, so the bars keep their spacing (capped at a year).
        val firstDay = day(maxOf(from, samples.firstOrNull()?.ts ?: from))
        val lastDay = day(minOf(to, samples.lastOrNull()?.ts ?: to).coerceAtLeast(from))
        val days = generateSequence(firstDay) { it.plusDays(1) }.takeWhile { !it.isAfter(lastDay) }.take(366).map { d ->
            val a = dayAcc[d] ?: DoubleArray(4)
            DayTotals(d, a[0], a[1].toLong(), a[2].toLong(), a[3].toLong())
        }.toList()

        val cells = heat.map { (k, w) ->
            val li = (k shr 32).toInt()
            val lo = k.toInt()
            HeatCell((li + 0.5) * dLat, (lo + 0.5) * dLon, w)
        }.sortedByDescending { it.weightMs }

        return Insights(
            from, to, samples.size, track.count { it.real }, distance, steps, motionMs,
            places, visits, home, cells, cellM, moving, away, days,
        )
    }

    /**
     * The rows as positions: a good fix is used as is; a row without one (heartbeat while STILL, a poor or
     * impossible fix) keeps the last good position, so time at a place still counts while the GPS is off.
     */
    private fun track(samples: List<Sample>): List<Point> {
        val out = ArrayList<Point>(samples.size)
        var last: Point? = null
        for (s in samples) {
            val acc = s.accuracyM ?: 50f
            var good = s.hasFix && acc <= MAX_ACCURACY_M
            if (good && last != null) {
                val d = Geo.distanceM(last.lat!!, last.lon!!, s.lat!!, s.lon!!)
                val sec = (s.ts - last.ts) / 1000.0
                if (sec > 0 && d / sec > MAX_SPEED_MPS && d > 1_000) good = false
            }
            val p = if (good) Point(s.ts, s.lat, s.lon, acc, s.motion, real = true)
            else Point(s.ts, last?.lat, last?.lon, last?.acc ?: acc, s.motion, real = false)
            if (good) last = p
            out += p
        }
        return out
    }

    private class Stay(val lat: Double, val lon: Double, val arrive: Long, val leave: Long)

    /** Stay points: runs of positions within [STAY_RADIUS_M] of the first one, lasting [STAY_MIN_MS] or more. */
    private fun stays(track: List<Point>): List<Stay> {
        val pts = track.filter { it.lat != null && it.lon != null }
        val out = ArrayList<Stay>()
        var i = 0
        while (i < pts.size) {
            val a = pts[i]
            var j = i + 1
            while (j < pts.size && pts[j].ts - pts[j - 1].ts <= MAX_GAP_MS &&
                Geo.distanceM(a.lat!!, a.lon!!, pts[j].lat!!, pts[j].lon!!) <= STAY_RADIUS_M
            ) j++
            val leave = pts[j - 1].ts
            if (leave - a.ts >= STAY_MIN_MS) {
                val run = pts.subList(i, j).filter { it.real }.ifEmpty { listOf(a) }
                out += Stay(run.map { it.lat!! }.average(), run.map { it.lon!! }.average(), a.ts, leave)
                i = j
            } else i++
        }
        return out
    }

    private class Cluster(var lat: Double, var lon: Double, var dwell: Long, val stays: MutableList<Stay> = ArrayList())

    /** Stays within [PLACE_MERGE_M] of a place's (dwell-weighted) centre are visits to it. */
    private fun places(stays: List<Stay>, zone: ZoneId): Pair<List<Place>, List<Visit>> {
        val clusters = ArrayList<Cluster>()
        for (s in stays) {
            val dwell = (s.leave - s.arrive).coerceAtLeast(1)
            val c = clusters.minByOrNull { Geo.distanceM(it.lat, it.lon, s.lat, s.lon) }
                ?.takeIf { Geo.distanceM(it.lat, it.lon, s.lat, s.lon) <= PLACE_MERGE_M }
            if (c == null) clusters += Cluster(s.lat, s.lon, dwell, mutableListOf(s))
            else {
                val w = c.dwell + dwell
                c.lat = (c.lat * c.dwell + s.lat * dwell) / w
                c.lon = (c.lon * c.dwell + s.lon * dwell) / w
                c.dwell = w
                c.stays += s
            }
        }
        val ranked = clusters.sortedByDescending { it.dwell }
        val places = ranked.mapIndexed { id, c ->
            val arrivals = c.stays.map { val t = Instant.ofEpochMilli(it.arrive).atZone(zone); t.hour * 60 + t.minute }.sorted()
            Place(
                id, c.lat, c.lon, c.stays.sumOf { it.leave - it.arrive }, c.stays.size,
                arrivals.getOrNull(arrivals.size / 2), c.stays.sumOf { nightOverlap(it.arrive, it.leave, zone) },
            )
        }
        val visits = ranked.flatMapIndexed { id, c -> c.stays.map { Visit(id, it.lat, it.lon, it.arrive, it.leave) } }.sortedBy { it.arrive }
        return places to visits
    }

    /** How much of [from, to] falls between midnight and 06:00 (local). */
    internal fun nightOverlap(from: Long, to: Long, zone: ZoneId): Long {
        var total = 0L
        var d = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
        while (!d.isAfter(last)) {
            val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = d.atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
            total += (minOf(to, end) - maxOf(from, start)).coerceAtLeast(0)
            d = d.plusDays(1)
        }
        return total
    }
}
