package com.pawnai.assistant.sensors

/**
 * Notices "drove, then got out and walked": a drive of at least [minDriveMs], then (within [maxGapMs]
 * of the last VEHICLE row) walking that lasts [walkConfirmMs]. It proposes the spot where the car
 * stopped: a STILL fix after the drive if there is one, else the last VEHICLE fix, else the first
 * walking fix. Getting off a bus or a train looks the same, which is why the result is flagged `auto`
 * and the feature is opt-in.
 *
 * Feed every logged [Sample] in order to [onSample]; it returns a proposal at most once per drive.
 */
class ParkingDetector(
    private val minDriveMs: Long = 3 * 60_000L,
    private val walkConfirmMs: Long = 60_000L,
    private val maxGapMs: Long = 10 * 60_000L,
) {
    data class Proposal(val ts: Long, val lat: Double, val lon: Double, val accuracyM: Float?, val driveMs: Long, val driveEnd: Long)

    private var prev: Sample? = null
    private var driveMs = 0L
    private var lastVehicle: Long? = null
    private var vehicleFix: Sample? = null
    private var stillFix: Sample? = null
    private var walkStart: Long? = null
    private var walkFix: Sample? = null

    fun reset() {
        prev = null; driveMs = 0; lastVehicle = null; vehicleFix = null; stillFix = null; walkStart = null; walkFix = null
    }

    fun onSample(s: Sample): Proposal? {
        val p = prev
        prev = s
        if (p != null && p.motion == Motion.VEHICLE) driveMs += (s.ts - p.ts).coerceIn(0, 2 * 60_000L)

        // A drive that ended too long ago without a walk is over.
        lastVehicle?.let { if (s.ts - it > maxGapMs && s.motion != Motion.VEHICLE) clearTrip() }

        when (s.motion) {
            Motion.VEHICLE -> {
                if (lastVehicle == null) driveMs = 0
                lastVehicle = s.ts
                if (s.hasFix) vehicleFix = s
                stillFix = null; walkStart = null; walkFix = null
            }
            Motion.STILL -> if (lastVehicle != null && walkStart == null && s.hasFix) stillFix = s
            Motion.WALKING -> if (lastVehicle != null && driveMs >= minDriveMs) {
                val start = walkStart ?: s.ts.also { walkStart = it }
                if (walkFix == null && s.hasFix) walkFix = s
                if (s.ts - start >= walkConfirmMs) {
                    val at = stillFix ?: vehicleFix ?: walkFix ?: s.takeIf { it.hasFix }
                    val proposal = at?.let { Proposal(s.ts, it.lat!!, it.lon!!, it.accuracyM, driveMs, lastVehicle!!) }
                    clearTrip()
                    return proposal
                }
            }
            Motion.UNKNOWN -> {}
        }
        return null
    }

    private fun clearTrip() {
        driveMs = 0; lastVehicle = null; vehicleFix = null; stillFix = null; walkStart = null; walkFix = null
    }
}
