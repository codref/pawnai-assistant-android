package com.pawnai.assistant.sensors

import com.pawnai.assistant.bridge.PhoneBridge
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.PhoneEvent
import kotlin.math.roundToInt
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Sensor recording → phone bridge: one TRACE event per finished 15-minute window (a summary, never the
 * raw rows) and one PLACE event per mark. Both go through [PhoneBridge.record], so they are dropped
 * unless the bridge and that category are on (see docs/PHONE_BRIDGE.md in pawn-server).
 */
internal object SensorBridge {
    private const val CURSOR = "trace"
    private const val MARK_CURSOR = "place"
    /** On first use (or after a long pause) send at most the last day. */
    private const val BACKLOG_MS = 24 * 3_600_000L
    private const val MAX_WINDOWS_PER_PASS = 96

    /** Queue the windows that finished since the last pass. Returns how many were queued. */
    fun queueTraces(bridge: PhoneBridge, store: SensorStore, now: Long = System.currentTimeMillis()): Int {
        if (!bridge.settings.current.isOn(EventKind.TRACE)) return 0
        val last = Traces.windowStart(now) // still open: wait for it to finish
        var start = maxOf(bridge.settings.lastSample(CURSOR), Traces.windowStart(now - BACKLOG_MS))
        var queued = 0
        var windows = 0
        while (start < last && windows < MAX_WINDOWS_PER_PASS) {
            val end = start + Traces.WINDOW_MS
            val rows = store.samples(start, end)
            if (rows.isNotEmpty()) {
                Traces.summarize(rows, start, end, store.lastBefore(start))?.let { if (bridge.record(traceEvent(it))) queued++ }
            }
            start = end
            windows++
            bridge.settings.setLastSample(CURSOR, start)
        }
        return queued
    }

    /**
     * Queue marks made since the last pass, including those saved before Parking & places was turned
     * on (new marks are also sent at once by SensorHost.share; the server drops the duplicate by key).
     */
    fun queueMarks(bridge: PhoneBridge, store: SensorStore): Int {
        if (!bridge.settings.current.isOn(EventKind.PLACE)) return 0
        val since = bridge.settings.lastSample(MARK_CURSOR)
        val fresh = store.marks().filter { it.ts > since }.sortedBy { it.ts }
        var queued = 0
        for (m in fresh) {
            if (bridge.record(placeEvent(m))) queued++
            bridge.settings.setLastSample(MARK_CURSOR, m.ts)
        }
        return queued
    }

    fun traceEvent(w: TraceWindow): PhoneEvent = PhoneEvent(
        EventKind.TRACE, w.start, "trace:${w.start}",
        buildJsonObject {
            put("window_s", (w.end - w.start) / 1000)
            put("samples", w.samples)
            putJsonObject("motion") { w.motionMs.forEach { (m, ms) -> if (ms > 0) put(m.wire, ms / 1000) } }
            put("distance_m", w.distanceM.roundToInt())
            w.steps?.let { put("steps", it) }
            putJsonArray("path") { w.path.forEach { (lat, lon) -> add(buildJsonArrayOf(lat, lon)) } }
            w.accuracyM?.let { put("accuracy_m", it.roundToInt()) }
            w.pressureHpa?.let { put("pressure_hpa", round1(it)) }
            w.tempC?.let { put("temp_c", round1(it)) }
            w.batteryTempC?.let { put("battery_temp_c", round1(it)) }
        },
    )

    fun placeEvent(m: Mark): PhoneEvent = PhoneEvent(
        EventKind.PLACE, m.ts, "place:${m.id}",
        buildJsonObject {
            put("kind", m.kind.wire)
            m.label?.let { put("label", it) }
            put("lat", m.lat); put("lon", m.lon)
            m.accuracyM?.let { put("accuracy_m", it.roundToInt()) }
            m.address?.let { put("address", it) }
            put("auto", m.auto)
            put("mark_id", m.id)
        },
    )

    private fun buildJsonArrayOf(lat: Double, lon: Double) =
        buildJsonArray { add(lat); add(lon) }

    private fun round1(v: Float) = (v * 10).roundToInt() / 10.0
}
