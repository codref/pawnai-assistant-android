package com.pawnai.assistant.sensors

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

class SensorsTest {
    @Test fun distanceAndBearing() {
        // Milan Duomo → Castello Sforzesco: ~1.15 km, roughly north-west.
        val d = Geo.distanceM(45.4642, 9.1900, 45.4705, 9.1795)
        assertThat(d).isCloseTo(1_100.0, within(80.0))
        assertThat(Geo.octant(Geo.bearingDeg(45.4642, 9.1900, 45.4705, 9.1795))).isEqualTo(7)
        assertThat(Geo.octant(Geo.bearingDeg(45.0, 9.0, 45.01, 9.0))).isEqualTo(0)
        assertThat(Geo.octant(Geo.bearingDeg(45.0, 9.0, 45.0, 9.01))).isEqualTo(2)
        assertThat(Geo.octant(359.0)).isEqualTo(0)
        assertThat(Geo.distanceM(45.0, 9.0, 45.0, 9.0)).isEqualTo(0.0)
    }

    @Test fun motionNeedsConfirmationAfterTheFirstReading() {
        val c = MotionClassifier(confirm = 2)
        assertThat(c.window(0.05, null)).isEqualTo(Motion.STILL) // first reading: taken at once
        assertThat(c.window(1.8, null)).isEqualTo(Motion.STILL) // one shake is not a walk
        assertThat(c.window(1.8, 1.2)).isEqualTo(Motion.WALKING)
        assertThat(c.window(0.5, 1.0)).isEqualTo(Motion.WALKING) // in between: keeps the state
        assertThat(c.window(0.4, 12.0)).isEqualTo(Motion.WALKING)
        assertThat(c.window(0.1, 14.0)).isEqualTo(Motion.VEHICLE) // speed wins over a quiet phone
        assertThat(c.window(0.05, 0.0)).isEqualTo(Motion.VEHICLE) // a traffic light
        assertThat(c.window(0.3, 9.0)).isEqualTo(Motion.VEHICLE)
        assertThat(c.window(0.05, 0.0)).isEqualTo(Motion.VEHICLE)
        assertThat(c.window(0.05, 0.0)).isEqualTo(Motion.STILL)
    }

    @Test fun magnitudeStd() {
        val flat = List(10) { floatArrayOf(0f, 0f, 9.81f) }
        assertThat(MotionClassifier.magnitudeStd(flat)).isCloseTo(0.0, within(1e-6))
        val shaky = List(10) { i -> floatArrayOf(0f, 0f, if (i % 2 == 0) 8f else 12f) }
        assertThat(MotionClassifier.magnitudeStd(shaky)).isCloseTo(2.0, within(1e-6))
    }

    @Test fun gpsIsOffWhileStill() {
        assertThat(SamplingPolicy.plan(Motion.STILL).gps).isFalse()
        assertThat(SamplingPolicy.plan(Motion.VEHICLE).intervalMs).isLessThan(SamplingPolicy.plan(Motion.WALKING).intervalMs)
    }
}
