package com.pawnai.assistant.sensors

import kotlin.math.sqrt

/**
 * STILL / WALKING / VEHICLE from one accelerometer window (the standard deviation of |a|, m/s²) and the
 * latest GPS speed, with hysteresis: a new state needs [confirm] windows in a row before it is taken,
 * so a traffic light or a pocket shuffle does not flip it.
 *
 * Rules (per window): speed ≥ [vehicleMps] → VEHICLE; otherwise a shaking phone (σ ≥ [walkStd]) →
 * WALKING; a quiet one (σ < [stillStd]) and no speed → STILL; anything in between keeps the state.
 * In a vehicle the phone can be quiet while moving, so speed wins over the accelerometer.
 */
class MotionClassifier(
    private val confirm: Int = 2,
    private val vehicleMps: Double = 6.0,
    private val walkStd: Double = 1.0,
    private val stillStd: Double = 0.25,
    private val stillMaxMps: Double = 1.0,
) {
    var state: Motion = Motion.UNKNOWN
        private set
    private var pending: Motion? = null
    private var streak = 0

    /** [speedMps]: the speed of a recent fix (null = none or too old). Returns the state after this window. */
    fun window(accelStd: Double, speedMps: Double?): Motion {
        val seen = when {
            speedMps != null && speedMps >= vehicleMps -> Motion.VEHICLE
            accelStd >= walkStd -> Motion.WALKING
            accelStd < stillStd && (speedMps == null || speedMps < stillMaxMps) -> Motion.STILL
            else -> null
        }
        if (seen == null || seen == state) { pending = null; streak = 0; return state }
        if (seen == pending) streak++ else { pending = seen; streak = 1 }
        // The first reading of all is taken at once: UNKNOWN has nothing to protect.
        if (streak >= confirm || state == Motion.UNKNOWN) { state = seen; pending = null; streak = 0 }
        return state
    }

    fun reset() { state = Motion.UNKNOWN; pending = null; streak = 0 }

    companion object {
        /** σ of the acceleration magnitude over one window of (x, y, z) readings. */
        fun magnitudeStd(xyz: List<FloatArray>): Double {
            if (xyz.size < 2) return 0.0
            val mags = xyz.map { sqrt((it[0] * it[0] + it[1] * it[1] + it[2] * it[2]).toDouble()) }
            val mean = mags.average()
            return sqrt(mags.sumOf { (it - mean) * (it - mean) } / mags.size)
        }
    }
}

/** How often to ask for a fix in each motion state: GPS off while still keeps the service cheap. */
object SamplingPolicy {
    data class Plan(val gps: Boolean, val intervalMs: Long, val minDistanceM: Float)

    fun plan(motion: Motion): Plan = when (motion) {
        Motion.STILL -> Plan(gps = false, intervalMs = 10 * 60_000L, minDistanceM = 50f)
        Motion.UNKNOWN -> Plan(gps = true, intervalMs = 60_000L, minDistanceM = 25f)
        Motion.WALKING -> Plan(gps = true, intervalMs = 30_000L, minDistanceM = 20f)
        Motion.VEHICLE -> Plan(gps = true, intervalMs = 10_000L, minDistanceM = 50f)
    }

    /** While still (no GPS), one location-less row this often keeps steps / pressure / temperature going. */
    const val HEARTBEAT_MS = 10 * 60_000L
}
