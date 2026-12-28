package com.pawnai.assistant.skills.calls

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.str
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlin.math.roundToLong

/** What to know before a call: who, what about, what was promised, the notes written for it. */
data class CallBrief(
    val eventId: String,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime? = null,
    val attendees: List<String> = emptyList(),
    val topics: List<String> = emptyList(),
    val commitments: List<String> = emptyList(),
    val prep: String = "",
    /** http(s) only; empty = nowhere to join. */
    val joinUrl: String = "",
    /** The event's start exactly as the server wrote it: what an alert is claimed under. */
    val startKey: String = "",
) {
    /** When its card has nothing left to say. */
    val over: ZonedDateTime get() = end ?: start.plus(NO_END)

    /**
     * The recording's name, `Product weekly 2026-12-28`: dated, because a take started with the name of an
     * earlier session is added to that one, and weekly calls share a title.
     */
    val session: String
        get() {
            val clean = title.replace(Regex("[^\\p{L}\\p{N}_\\s.,&+()-]"), " ").trim().replace(Regex("\\s+"), " ").take(60).trim()
            return "${clean.ifEmpty { "Call" }} ${start.toLocalDate()}"
        }

    /** "Ada, Bob e Carla", by first name. */
    fun people(lang: Lang, limit: Int = 3): String {
        val first = attendees.mapNotNull { who ->
            who.replace(Regex("[<(].*$"), "").trim().substringBefore('@').split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() }
        }
        val it = lang.canonical == Lang.IT
        return when {
            first.size > limit -> first.take(limit).joinToString(", ") + (first.size - limit).let { n -> if (it) " e altri $n" else " and $n more" }
            first.size > 1 -> first.dropLast(1).joinToString(", ") + (if (it) " e " else " and ") + first.last()
            else -> first.firstOrNull().orEmpty()
        }
    }

    /** The one thing said aloud: "Tra 10 minuti: Product weekly, con Ada e Bob." */
    fun sentence(now: ZonedDateTime, lang: Lang): String {
        val it = lang.canonical == Lang.IT
        val minutes = (Duration.between(now, start).toMillis() / 60_000.0).roundToLong()
        val whenIt = when {
            minutes > 1 -> if (it) "Tra $minutes minuti" else "In $minutes minutes"
            minutes >= 0 -> if (it) "Tra un minuto" else "In a minute"
            else -> if (it) "È già iniziata" else "Already started"
        }
        val who = people(lang)
        return "$whenIt: $title" + (if (who.isEmpty()) "" else if (it) ", con $who" else ", with $who") + "."
    }

    companion object {
        private val NO_END: Duration = Duration.ofMinutes(30)

        /** `call_brief` arguments, as pawn-server sends them (contracts/voice/alerts.json). */
        fun of(o: JsonObject, zone: ZoneId = ZoneId.systemDefault(), startKey: String = ""): CallBrief? {
            val start = time(o.str("start"), zone) ?: return null
            return CallBrief(
                eventId = o.str("event_id").orEmpty(),
                title = o.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return null,
                start = start, end = time(o.str("end"), zone),
                attendees = o.texts("attendees"), topics = o.texts("topics"), commitments = o.texts("commitments"),
                prep = o.str("prep").orEmpty(), joinUrl = link(o.str("join_url")), startKey = startKey,
            )
        }

        /** An event of the planner (`GET /v1/planner/events`); null when it is not a call to be ready for. */
        fun ofEvent(o: JsonObject, zone: ZoneId = ZoneId.systemDefault()): CallBrief? {
            val start = time(o.str("start"), zone) ?: return null
            val end = time(o.str("end"), zone)
            if (o.yes("cancelled") || o.yes("all_day") || o.str("my_response") == "declined") return null
            if (end != null && Duration.between(start, end) >= Duration.ofHours(23)) return null
            return CallBrief(
                eventId = o.str("id").orEmpty(), title = o.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: "Call",
                start = start, end = end, attendees = o.texts("attendees"), topics = o.texts("topics"),
                prep = o.str("prep").orEmpty(), joinUrl = link(o.str("meeting_url")), startKey = o.str("start").orEmpty(),
            )
        }

        /** An ISO time with a clock part, in [zone]; without an offset it is local. */
        internal fun time(raw: String?, zone: ZoneId): ZonedDateTime? {
            val text = raw?.trim()?.takeIf { 'T' in it } ?: return null
            return runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone) }.getOrNull()
                ?: runCatching { LocalDateTime.parse(text).atZone(zone) }.getOrNull()
        }

        private fun link(raw: String?) = raw?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()
        private fun JsonObject.yes(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
        private fun JsonObject.texts(key: String) = (this[key] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { t -> t.isNotEmpty() } }.orEmpty()
    }
}

/** The host's calendar: what is planned, and the briefing card on the screen. */
interface CallDesk {
    val configured: Boolean

    /** The timed events of today and tomorrow, in order. Throws when the planner cannot be read. */
    suspend fun upcoming(today: LocalDate): List<CallBrief>

    /** Put its card on the Console. */
    fun show(brief: CallBrief)

    /** Have its notes written; they land on the card. */
    fun prepare(brief: CallBrief)
}
