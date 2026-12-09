package com.pawnai.assistant.sensors

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

class TracesAndParkingTest {
    private val min = 60_000L
    private val t0 = 1_764_000_000_000L - Math.floorMod(1_764_000_000_000L, Traces.WINDOW_MS)

    @Test fun windowsAlignToTheQuarterHour() {
        assertThat(Traces.windowStart(t0 + 14 * min)).isEqualTo(t0)
        assertThat(Traces.windowStart(t0 + 15 * min)).isEqualTo(t0 + 15 * min)
    }

    @Test fun summarizesAWalk() {
        val before = Sample(t0 - 2 * min, 45.0, 9.0, 10f, motion = Motion.STILL, steps = 900)
        val rows = (0 until 30).map { i ->
            Sample(t0 + i * 30_000L, 45.0 + i * 0.0001, 9.0, 8f, motion = Motion.WALKING, steps = 1_000L + i * 40, pressureHpa = 1000f + i % 2)
        }
        val w = Traces.summarize(rows + Sample(t0 + 20 * min, 46.0, 9.0), t0, before = before)!!
        assertThat(w.samples).isEqualTo(30)
        assertThat(w.steps).isEqualTo(100L + 29 * 40)
        assertThat(w.motionMs[Motion.WALKING]).isEqualTo(15 * min)
        assertThat(w.motionMs[Motion.STILL]).isNull() // before.ts == t0 - 2 min but the first row is at t0
        assertThat(w.distanceM).isCloseTo(29 * 11.1, within(15.0))
        assertThat(w.path).hasSize(Traces.MAX_PATH)
        assertThat(w.path.first()).isEqualTo(45.0 to 9.0)
        assertThat(w.path.last().first).isCloseTo(45.0029, within(1e-9))
        assertThat(w.pressureHpa).isCloseTo(1000.5f, within(0.1f))
        assertThat(w.accuracyM).isEqualTo(8f)
        assertThat(Traces.summarize(emptyList(), t0)).isNull()
    }

    @Test fun stillWindowWithoutFixes() {
        val rows = listOf(Sample(t0 + 5 * min, motion = Motion.STILL), Sample(t0 + 14 * min, motion = Motion.STILL))
        val w = Traces.summarize(rows, t0, before = Sample(t0 - 5 * min, motion = Motion.STILL))!!
        assertThat(w.path).isEmpty()
        assertThat(w.motionMs[Motion.STILL]).isEqualTo(15 * min)
        assertThat(w.steps).isNull()
        assertThat(w.distanceM).isZero()
    }

    /** 10 minutes of driving (10 s fixes), a stop, then walking away. */
    private fun driveThenWalk(walkMinutes: Int, drive: Int = 10): List<Sample> = buildList {
        for (i in 0..drive * 6) add(Sample(t0 + i * 10_000L, 45.0 + i * 0.0003, 9.0, 8f, speedMps = 12f, motion = Motion.VEHICLE))
        val stop = t0 + drive * min
        add(Sample(stop + 20_000, 45.0 + drive * 6 * 0.0003 + 0.0001, 9.0, 6f, motion = Motion.STILL))
        for (i in 0..walkMinutes * 2) add(Sample(stop + 60_000 + i * 30_000L, 45.02 + i * 0.0002, 9.0, 8f, motion = Motion.WALKING))
    }

    @Test fun detectsParkingAtTheStillFix() {
        val d = ParkingDetector()
        val proposals = driveThenWalk(3).mapNotNull(d::onSample)
        assertThat(proposals).hasSize(1)
        val p = proposals.single()
        assertThat(p.lat).isCloseTo(45.0181, within(1e-6))
        assertThat(p.accuracyM).isEqualTo(6f)
        assertThat(p.driveMs).isCloseTo(10 * min, within(30_000L))
    }

    @Test fun noParkingForShortDrivesOrShortWalks() {
        assertThat(driveThenWalk(3, drive = 2).mapNotNull(ParkingDetector()::onSample)).isEmpty()
        // Walks for 30 s then drives on: a traffic light, not a parking.
        val d = ParkingDetector()
        val rows = driveThenWalk(0) + Sample(t0 + 12 * min, 45.03, 9.0, 8f, motion = Motion.VEHICLE)
        assertThat(rows.mapNotNull(d::onSample)).isEmpty()
    }

    @Test fun aLongStopEndsTheTrip() {
        val d = ParkingDetector()
        val rows = driveThenWalk(0).dropLast(1) +
            Sample(t0 + 40 * min, motion = Motion.STILL) +
            (0..4).map { Sample(t0 + 41 * min + it * 30_000L, 45.02, 9.0, 8f, motion = Motion.WALKING) }
        assertThat(rows.mapNotNull(d::onSample)).isEmpty()
    }
}
