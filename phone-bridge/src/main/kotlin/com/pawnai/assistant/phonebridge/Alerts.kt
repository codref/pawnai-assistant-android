package com.pawnai.assistant.phonebridge

import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.str
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** What a phone rings by itself (pawnai docs/PHONE_BRIDGE.md "Alerts"). */
data class Alert(
    val kind: Kind,
    val id: String,
    /** When it goes off, epoch ms. */
    val at: Long,
    val text: String,
    val state: State = State.WAITING,
    /** The time was pawn's guess, nobody said it. */
    val guess: Boolean = false,
    /** Calls: what the claim is recorded under; a moved event is a new alert. */
    val startKey: String = "",
    /** Calls: when it starts, and when its card has nothing left to say. */
    val start: Long = 0,
    val over: Long = 0,
    /** Calls: the `call_brief` arguments. */
    val brief: JsonObject? = null,
    /** Calls: its card is on the screen. */
    val open: Boolean = false,
) {
    enum class Kind { REMINDER, CALL }

    enum class State {
        /** An alarm is set for it. */
        WAITING,
        /** It went off here and waits for the user. */
        RUNG,
        /** It went off somewhere else, or too long ago: listed, never rung. */
        QUIET,
    }

    val key: String get() = "$kind:$id" + if (startKey.isEmpty()) "" else ":$startKey"
}

/** What the user did with a reminder, on its way to the server: snoozed [until] then (epoch ms), or done with it (null). */
data class AlertOp(val id: String, val until: Long? = null)

/** `GET /v1/devices/{id}/alerts`. */
data class AlertFeed(val reminders: List<Alert>, val calls: List<Alert>, val errors: Set<String> = emptySet()) {
    companion object {
        fun of(o: JsonObject): AlertFeed = AlertFeed(
            reminders = rows(o, "reminders").mapNotNull { r ->
                Alert(
                    Alert.Kind.REMINDER, r.str("id") ?: return@mapNotNull null, millis(r.str("at")) ?: return@mapNotNull null,
                    text = r.str("text").orEmpty(),
                    state = if (r.str("state") == "pending") Alert.State.WAITING else Alert.State.QUIET,
                    guess = (r["guess"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            },
            calls = rows(o, "calls").mapNotNull { c ->
                val brief = c["brief"] as? JsonObject ?: return@mapNotNull null
                val start = millis(brief.str("start")) ?: return@mapNotNull null
                Alert(
                    Alert.Kind.CALL, c.str("id") ?: return@mapNotNull null, millis(c.str("at")) ?: return@mapNotNull null,
                    text = brief.str("title").orEmpty(), startKey = c.str("start_key").orEmpty(),
                    start = start, over = millis(brief.str("end")) ?: (start + NO_END_MS), brief = brief,
                )
            },
            errors = (o["errors"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet(),
        )

        private const val NO_END_MS = 30 * 60_000L
        private fun rows(o: JsonObject, key: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        private fun millis(iso: String?): Long? = iso?.let {
            runCatching { OffsetDateTime.parse(it).toInstant() }.recoverCatching { _ -> Instant.parse(it + "Z") }.getOrNull()?.toEpochMilli()
        }
    }
}

/**
 * This phone's copy of what is coming. The server's list and what happened here meet in [merge]: an alert
 * that rang, was snoozed or closed here stays so until the server has heard of it.
 */
data class AlertBook(val alerts: List<Alert> = emptyList(), val ops: List<AlertOp> = emptyList()) {
    val reminders: List<Alert> get() = alerts.filter { it.kind == Alert.Kind.REMINDER }.sortedBy { it.at }
    val calls: List<Alert> get() = alerts.filter { it.kind == Alert.Kind.CALL }.sortedBy { it.start }

    operator fun get(key: String): Alert? = alerts.firstOrNull { it.key == key }

    /** When the next alarm has to go off; null = nothing waits. */
    fun next(): Long? = alerts.filter { it.state == Alert.State.WAITING }.minOfOrNull { it.at }

    fun due(now: Long): List<Alert> = alerts.filter { it.state == Alert.State.WAITING && it.at <= now }.sortedBy { it.at }

    fun merge(feed: AlertFeed, now: Long): AlertBook {
        val mine = alerts.associateBy { it.key }
        val touched = ops.map { it.id }.toSet()
        val reminders = if ("reminders" in feed.errors) reminders else {
            feed.reminders.filter { it.id !in touched }.map { r -> reminder(r, mine[r.key], now) } + reminders.filter { it.id in touched }
        }
        val calls = if ("calls" in feed.errors) calls else {
            val listed = feed.calls.map { c -> call(c, mine[c.key], now) }
            val keys = listed.map { it.key }.toSet()
            // The feed drops a call soon after it starts; its card stays until it is over. One shown on request
            // may lie past the feed's window. A card that waits for a call no longer listed goes: it was moved.
            listed + calls.filter { it.key !in keys && it.open && (it.state == Alert.State.QUIET || it.start <= now) }
        }
        return copy(alerts = reminders + calls).prune(now)
    }

    private fun reminder(r: Alert, old: Alert?, now: Long): Alert = when {
        old != null && old.at == r.at && old.state == Alert.State.RUNG -> r.copy(state = Alert.State.RUNG)
        r.state == Alert.State.WAITING -> r.copy(state = if (now - r.at > STALE_MS) Alert.State.QUIET else Alert.State.WAITING)
        // The server went first while the alarm here was late: ringing twice is better than not at all.
        old != null && old.at == r.at && old.state == Alert.State.WAITING && now - r.at in 0..LATE_MS -> r.copy(state = Alert.State.WAITING)
        else -> r
    }

    private fun call(c: Alert, old: Alert?, now: Long): Alert = when {
        old == null -> if (now - c.start > LATE_MS) c.copy(state = Alert.State.QUIET) else c
        // Notes written here meanwhile are not in the feed's copy yet.
        else -> c.copy(state = old.state, open = old.open, at = if (old.state == Alert.State.WAITING) maxOf(c.at, old.at) else c.at,
            brief = if (c.brief?.str("prep").isNullOrBlank() && !old.brief?.str("prep").isNullOrBlank()) old.brief else c.brief)
    }

    /** Calls that are over leave. */
    fun prune(now: Long): AlertBook = copy(alerts = alerts.filter { it.kind != Alert.Kind.CALL || it.over > now })

    /** It went off: here ([ring]), or on another of the user's devices. */
    fun wentOff(key: String, ring: Boolean): AlertBook = edit(key) {
        it.copy(state = if (ring) Alert.State.RUNG else Alert.State.QUIET, open = it.kind == Alert.Kind.CALL && (ring || it.open))
    }

    fun done(id: String): AlertBook =
        copy(alerts = alerts.filterNot { it.kind == Alert.Kind.REMINDER && it.id == id }, ops = ops.filter { it.id != id } + AlertOp(id))

    fun snooze(key: String, until: Long): AlertBook {
        val a = get(key) ?: return this
        val moved = edit(key) { it.copy(at = until, state = Alert.State.WAITING, open = false) }
        return if (a.kind == Alert.Kind.CALL) moved else moved.copy(ops = ops.filter { it.id != a.id } + AlertOp(a.id, until))
    }

    /** The server knows [op]. */
    fun sent(op: AlertOp): AlertBook = copy(ops = ops - op)

    /** Put a call's card on the screen; its alarm, if one waits, stays. */
    fun show(call: Alert): AlertBook {
        val old = get(call.key) ?: return copy(alerts = alerts + call.copy(state = Alert.State.QUIET, open = true))
        return edit(old.key) { it.copy(open = true) }
    }

    fun close(key: String): AlertBook = edit(key) { it.copy(open = false) }

    fun withPrep(key: String, prep: String): AlertBook =
        edit(key) { a -> a.copy(brief = a.brief?.let { JsonObject(it + ("prep" to JsonPrimitive(prep))) }) }

    private fun edit(key: String, f: (Alert) -> Alert): AlertBook = copy(alerts = alerts.map { if (it.key == key) f(it) else it })

    fun encode(): String = buildJsonObject {
        put("alerts", JsonArray(alerts.map { a ->
            buildJsonObject {
                put("kind", a.kind.name); put("id", a.id); put("at", a.at); put("text", a.text); put("state", a.state.name)
                put("guess", a.guess); put("start_key", a.startKey); put("start", a.start); put("over", a.over); put("open", a.open)
                a.brief?.let { put("brief", it) }
            }
        }))
        put("ops", JsonArray(ops.map { op -> buildJsonObject { put("id", op.id); op.until?.let { put("until", it) } } }))
    }.toString()

    companion object {
        /** A reminder found this long after its time is listed, not rung. */
        private const val STALE_MS = 12 * 3_600_000L
        private const val LATE_MS = 10 * 60_000L

        /** What [encode] wrote; anything unreadable is an empty book (the server has the list). */
        fun decode(text: String?): AlertBook = runCatching {
            val o = PawnHttp.parse(text ?: return AlertBook())
            fun yes(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.booleanOrNull == true
            fun long(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.longOrNull
            AlertBook(
                alerts = (o["alerts"] as? JsonArray).orEmpty().map { it as JsonObject }.map { a ->
                    Alert(
                        Alert.Kind.valueOf(a.str("kind")!!), a.str("id")!!, long(a, "at")!!, a.str("text").orEmpty(), Alert.State.valueOf(a.str("state")!!),
                        yes(a, "guess"), a.str("start_key").orEmpty(), long(a, "start") ?: 0, long(a, "over") ?: 0, a["brief"] as? JsonObject, yes(a, "open"),
                    )
                },
                ops = (o["ops"] as? JsonArray).orEmpty().map { it as JsonObject }.map { AlertOp(it.str("id")!!, long(it, "until")) },
            )
        }.getOrDefault(AlertBook())
    }
}
