package com.pawnai.assistant.sensors

/** How the phone is moving, from accelerometer variance and GPS speed ([MotionClassifier]). */
enum class Motion(val wire: String) {
    UNKNOWN("unknown"), STILL("still"), WALKING("walking"), VEHICLE("vehicle");

    companion object {
        fun of(wire: String?): Motion = entries.firstOrNull { it.wire == wire } ?: UNKNOWN
    }
}

/**
 * One row of the sensor log. Location fields are null for heartbeat rows (written while STILL with the
 * GPS off). [steps] is the raw step counter since boot (it resets on reboot: analytics take deltas and
 * drop negative ones). [tempC] is a real ambient sensor; [batteryTempC] is the proxy most phones have.
 */
data class Sample(
    val ts: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val speedMps: Float? = null,
    val altitudeM: Double? = null,
    val motion: Motion = Motion.UNKNOWN,
    val steps: Long? = null,
    val pressureHpa: Float? = null,
    val tempC: Float? = null,
    val batteryTempC: Float? = null,
) {
    val hasFix: Boolean get() = lat != null && lon != null
}

enum class MarkKind(val wire: String) {
    PARKING("parking"), PLACE("place");

    companion object {
        fun of(wire: String?): MarkKind = entries.firstOrNull { it.wire == wire } ?: PLACE
    }
}

/** A point the user (or, later, the parking detector: [auto]) marked. */
data class Mark(
    val id: Long,
    val ts: Long,
    val kind: MarkKind,
    val label: String?,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
    val address: String? = null,
    val auto: Boolean = false,
)
