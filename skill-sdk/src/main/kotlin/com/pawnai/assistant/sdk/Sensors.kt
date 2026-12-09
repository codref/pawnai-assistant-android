package com.pawnai.assistant.sdk

/** What a mark is: where the car was left, or a place the user named. */
enum class PlaceKind { PARKING, PLACE }

/** A marked point as skills see it. [address] = reverse-geocoded, when the phone could. */
data class PlaceMark(
    val id: Long,
    val kind: PlaceKind,
    val label: String?,
    val atMillis: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float? = null,
    val address: String? = null,
    /** Found by the parking detector rather than marked by the user. */
    val auto: Boolean = false,
)

/** Where [mark] is from here: null distance / bearing when there is no current fix. */
data class PlaceRelative(val mark: PlaceMark, val distanceM: Double?, val bearingDeg: Double?)

/** The time span a summary covers. WEEK and MONTH are the last 7 / 30 days, today included. */
enum class StatsRange { TODAY, YESTERDAY, WEEK, MONTH }

/** A place the user spent time at. [name] = a named mark nearby (or null); [home] = where the nights go. */
data class PlaceStat(
    val name: String?,
    val address: String?,
    val lat: Double,
    val lon: Double,
    val dwellMs: Long,
    val visits: Int,
    val home: Boolean = false,
)

/** What the sensor log says about [range]. [samples] = 0 means nothing was logged. */
data class SensorSummary(
    val range: StatsRange,
    val fromMillis: Long,
    val toMillis: Long,
    val samples: Int,
    val distanceM: Double,
    /** Null when the phone has no step counter (or physical-activity permission is missing). */
    val steps: Long?,
    val walkingMs: Long,
    val vehicleMs: Long,
    /** Most time first. */
    val places: List<PlaceStat>,
)

class SensorException(val reason: Reason, message: String = reason.name) : Exception(message) {
    enum class Reason { NO_PERMISSION, NO_FIX, NOT_STARTED, FAILED }
}

/**
 * Sensor recording (the app's location / motion / environment log) and the marks on it. Marking works
 * with logging off too: it takes one fresh fix.
 */
interface SensorControl {
    /** The logging switch. */
    val enabled: Boolean
    /** Throws [SensorException] (NO_PERMISSION, NOT_STARTED when the location service was refused). */
    suspend fun setEnabled(on: Boolean)
    /** Mark where the phone is now. Throws [SensorException] (NO_PERMISSION, NO_FIX). */
    suspend fun mark(kind: PlaceKind, label: String? = null): PlaceMark
    /** The newest mark of [kind] (with [label], matched loosely, for places); null when there is none. */
    fun lastMark(kind: PlaceKind, label: String? = null): PlaceMark?
    /** Distance and bearing from the current position (a fresh fix when it can get one). */
    suspend fun relative(mark: PlaceMark): PlaceRelative
    /** Show [mark] to the user outside the conversation (a notification that opens a map). */
    fun reveal(mark: PlaceMark) {}
    /** Habits from the log (distance, steps, time per place); null when the host has no log. */
    suspend fun summary(range: StatsRange): SensorSummary? = null
}
