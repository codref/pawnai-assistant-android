package com.pawnai.assistant.sensors

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class AnalyticsTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val home = 45.4642 to 9.1900
    private val work = 45.4780 to 9.1900 // ~1.5 km north
    private val min = 60_000L
    private val hour = 60 * min

    /** Monday 2026-12-07 00:00 UTC. */
    private val monday = LocalDate.of(2026, 12, 7).atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * One weekday: home until 08:00 (heartbeats, one fix), a 30-minute walk north, work until 17:30, a
     * 10-minute drive back, home until midnight. Steps grow on the walk.
     */
    private fun day(start: Long, stepsAt: Long): List<Sample> {
        val out = ArrayList<Sample>()
        out += Sample(start, home.first, home.second, 10f, motion = Motion.STILL, steps = stepsAt)
        var t = start + 10 * min
        while (t < start + 8 * hour) { out += Sample(t, motion = Motion.STILL); t += 10 * min }
        // Walk: 60 fixes, 30 s apart.
        for (i in 0..60) {
            val f = i / 60.0
            out += Sample(
                start + 8 * hour + i * 30_000L, home.first + (work.first - home.first) * f, home.second, 8f,
                speedMps = 1.4f, motion = Motion.WALKING, steps = stepsAt + i * 40L,
            )
        }
        t = start + 8 * hour + 31 * min
        while (t < start + 17 * hour + 30 * min) { out += Sample(t, work.first, work.second, 15f, motion = Motion.STILL); t += 10 * min }
        for (i in 0..20) {
            val f = i / 20.0
            out += Sample(start + 17 * hour + 30 * min + i * 30_000L, work.first + (home.first - work.first) * f, home.second, 8f, speedMps = 10f, motion = Motion.VEHICLE)
        }
        t = start + 17 * hour + 41 * min
        while (t < start + 24 * hour) { out += Sample(t, home.first, home.second, 12f, motion = Motion.STILL); t += 10 * min }
        return out
    }

    private fun week(): List<Sample> = (0 until 5).flatMap { d -> day(monday + d * 24 * hour, 50_000L - d * 10_000L) }

    @Test fun findsHomeAndWork() {
        val rows = week()
        val r = Analytics.insights(rows, monday, monday + 5 * 24 * hour, zone)
        assertThat(r.places).hasSize(2)
        val h = r.home!!
        assertThat(Geo.distanceM(h.lat, h.lon, home.first, home.second)).isLessThan(50.0)
        assertThat(h.id).isEqualTo(0) // most dwell
        val w = r.places.first { it !== h }
        assertThat(Geo.distanceM(w.lat, w.lon, work.first, work.second)).isLessThan(50.0)
        assertThat(w.visits).isEqualTo(5)
        assertThat(w.usualArrivalMin).isBetween(8 * 60 + 25, 8 * 60 + 45)
        assertThat(w.dwellMs / 5).isCloseTo(9 * hour - 10 * min, within(30 * min))
    }

    @Test fun distanceStepsAndMotion() {
        val r = Analytics.insights(week(), monday, monday + 5 * 24 * hour, zone)
        // Two ~1.53 km legs a day; jitter at home / work is not distance.
        assertThat(r.distanceM).isCloseTo(5 * 2 * 1_535.0, within(300.0))
        // 60 × 40 steps a day; the counter "reboots" (goes down) between days and that is dropped.
        assertThat(r.steps).isEqualTo(5 * 2_400L)
        assertThat(r.walkingMs).isCloseTo(5 * 30 * min, within(5 * min))
        assertThat(r.vehicleMs).isCloseTo(5 * 10 * min, within(5 * min))
        assertThat(r.days).hasSize(5)
        assertThat(r.days[0].steps).isEqualTo(2_400L)
        assertThat(r.days[0].distanceM).isCloseTo(3_070.0, within(100.0))
        // Monday 08:00 is movement; Monday 03:00 is not; Monday 10:00 is away from home.
        assertThat(r.moving[0][8]).isGreaterThan(20 * min)
        assertThat(r.moving[0][3]).isZero()
        assertThat(r.away!![0][10]).isGreaterThan(50 * min)
        assertThat(r.away!![0][3]).isZero()
    }

    @Test fun heatmapWeightsTimeSpent() {
        val r = Analytics.insights(week(), monday, monday + 5 * 24 * hour, zone)
        val top = r.heat.first()
        assertThat(Geo.distanceM(top.lat, top.lon, home.first, home.second)).isLessThan(r.heatCellM)
        assertThat(r.heat[1].let { Geo.distanceM(it.lat, it.lon, work.first, work.second) }).isLessThan(r.heatCellM)
        assertThat(r.heat.sumOf { it.weightMs }).isCloseTo(r.loggedMs, within(30 * min))
    }

    @Test fun glitchesAndPoorFixesAreIgnored() {
        val t = monday + 12 * hour
        val rows = listOf(
            Sample(t, home.first, home.second, 10f, motion = Motion.STILL),
            Sample(t + min, 46.5, 9.19, 10f, motion = Motion.STILL), // 115 km in a minute
            Sample(t + 2 * min, home.first + 0.01, home.second, 900f, motion = Motion.STILL), // ±900 m
            Sample(t + 3 * min, home.first, home.second, 10f, motion = Motion.STILL),
        )
        val r = Analytics.insights(rows, t, t + hour, zone)
        assertThat(r.fixes).isEqualTo(2)
        assertThat(r.distanceM).isZero()
        assertThat(r.heat).hasSize(1)
    }

    @Test fun nightOverlap() {
        val t = monday + 22 * hour
        assertThat(Analytics.nightOverlap(t, t + 10 * hour, zone)).isEqualTo(6 * hour)
        assertThat(Analytics.nightOverlap(monday + 9 * hour, monday + 17 * hour, zone)).isZero()
    }

    @Test fun emptyLog() {
        val r = Analytics.insights(emptyList(), monday, monday + hour, zone)
        assertThat(r.places).isEmpty()
        assertThat(r.home).isNull()
        assertThat(r.distanceM).isZero()
        assertThat(r.days).hasSize(1)
    }
}
