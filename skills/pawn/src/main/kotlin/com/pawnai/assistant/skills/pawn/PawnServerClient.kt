package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.Sse
import com.pawnai.assistant.sdk.str
import java.io.BufferedReader
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Where pawn-server lives. Provided by the app (settings, Keystore-encrypted token). */
interface PawnServerSettings {
    val url: String
    val token: String
    val configured: Boolean get() = url.isNotBlank()
    /** This phone's pawn-server device id (phone bridge registration); empty = not registered. */
    val deviceId: String get() = ""
    /** Catalog id (`provider@model`) for voice turns; empty = the server's voice model. */
    val model: String get() = ""
}

/** `POST /v1/pawn/voice/session`: the device's rolling conversation. */
data class VoiceSession(
    val conversation: String,
    val resumed: Boolean,
    val turns: Int = 0,
    val model: String? = null,
)

/** `POST /v1/assistants/drops`: what to say, and whether the same text was already dropped. */
data class DropReceipt(
    val speak: String,
    val id: String? = null,
    val duplicate: Boolean = false,
    /** When a reminder will ring (ISO time); null for a plain note. */
    val remindAt: String? = null,
)

class PawnServerException(message: String, cause: Throwable? = null, val code: Int? = null) : IOException(message, cause)

/** A voice conversation another assistant could hand over (`GET /v1/pawn/voice/active`). */
data class VoiceThread(
    val conversation: String,
    val deviceName: String? = null,
    val lastAnswer: String? = null,
    val fromDevice: String? = null,
)

/** [text] is to be spoken; [display] (markdown, optional) is detail for the screen only. */
data class VoiceAnswer(
    val text: String,
    val access: String = "chat",
    val controls: List<String> = emptyList(),
    val runId: String? = null,
    val display: String? = null,
    /** The catalog id that answered (`done.model`), when the server says. */
    val model: String? = null,
)

/** One speaker turn of a session transcript; [speaker] is the gallery name when the server knows it. */
data class TranscriptTurn(val label: String, val speaker: String?, val start: Double, val end: Double, val text: String)

/** `GET /v1/sessions/{session}/transcript`: what has been transcribed so far. */
data class SessionTranscript(val session: String, val duration: Double, val turns: List<TranscriptTurn>, val files: Int)

/** [kind]: question | commitment | affirmation; [quote] = the words it came from. */
data class LiveCard(val kind: String, val text: String, val why: String = "", val quote: String = "")

data class LiveInsights(val summary: String, val topics: List<String>, val cards: List<LiveCard>)

/**
 * Client for pawn-server `POST /v1/pawn/voice` (Server-Sent Events: progress / answer / error / done),
 * the same protocol as the Linux assistant's plugin. Blocking; call from an IO dispatcher.
 */
class PawnServerClient(
    private val baseUrl: String,
    private val token: String = "",
    private val timeoutMs: Int = 90_000,
) {
    private val http = PawnHttp(baseUrl)

    fun voice(
        conversation: String,
        message: String,
        access: String = "chat",
        lang: String = "it",
        deviceId: String? = null,
        model: String? = null,
        onProgress: (String) -> Unit = {},
    ): VoiceAnswer {
        val body = buildJsonObject {
            put("conversation", conversation); put("message", message); put("access", access); put("lang", lang)
            if (!deviceId.isNullOrBlank()) put("device_id", deviceId)
            if (!model.isNullOrBlank()) put("model", model)
        }
        return mapped {
            http.open("POST", "/v1/pawn/voice", token, body, timeoutMs, accept = "text/event-stream")
                .use { readVoiceStream(it.reader, access, onProgress) }
        }
    }

    /** This device's rolling conversation: resumed while recent, else (or with [new]) a fresh one. */
    fun session(deviceId: String, lang: String = "it", new: Boolean = false): VoiceSession {
        val o = json("POST", "/v1/pawn/voice/session", buildJsonObject {
            put("device_id", deviceId); put("lang", lang); if (new) put("new", true)
        })
        return parseSession(o)
    }

    /**
     * Save one quick drop (`POST /v1/assistants/drops`): no model turn, works in locked access.
     * With [whenSaid] (a time phrase as said, "" = pick one) it is a reminder.
     * Throws [PawnServerException] with the HTTP code (422 empty, 401 bad token, 503 no vault).
     */
    fun drop(text: String, deviceId: String? = null, lang: String = "it", whenSaid: String? = null): DropReceipt {
        val o = json("POST", "/v1/assistants/drops", buildJsonObject {
            put("text", text); put("lang", lang)
            if (whenSaid != null) put("when", whenSaid)
            if (!deviceId.isNullOrBlank()) put("device_id", deviceId)
        })
        return parseDrop(o)
    }

    /** Catalog ids the server offers (`GET /v1/pawn/models`), for the Brain settings. */
    fun models(): List<String> {
        val o = json("GET", "/v1/pawn/models", null)
        return (o["models"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("id") }.orEmpty()
    }

    /** Newest voice conversation not held by [excludeDevice], or null. */
    fun activeThread(excludeDevice: String?): VoiceThread? {
        val o = json("GET", "/v1/pawn/voice/active" + PawnHttp.query("exclude_device" to excludeDevice), null)
        val t = o["thread"] as? JsonObject ?: return null
        val conv = t.str("conversation") ?: return null
        return VoiceThread(conv, t.str("device_name"), t.str("last_answer"))
    }

    /** Take [conversation] over on [deviceId]; access restarts as chat on the server side. */
    fun claim(conversation: String, deviceId: String): VoiceThread {
        val path = "/v1/pawn/voice/" + PawnHttp.enc(conversation).replace("%3A", ":") + "/claim"
        val o = json("POST", path, buildJsonObject { put("device_id", deviceId) })
        return VoiceThread(o.str("conversation") ?: conversation, o.str("device_name"), o.str("last_answer"), o.str("from_device"))
    }

    /** The session's transcript so far; null while nothing of it has been transcribed (404). */
    fun transcript(session: String): SessionTranscript? = try {
        parseTranscript(json("GET", "/v1/sessions/" + PawnHttp.enc(session) + "/transcript", null), session)
    } catch (e: PawnServerException) {
        if (e.code == 404) null else throw e
    }

    /** True when the server already has a session with this name (a new take under it would add to it). */
    fun sessionExists(session: String): Boolean = try {
        json("GET", "/v1/sessions/" + PawnHttp.enc(session), null); true
    } catch (e: PawnServerException) {
        if (e.code == 404) false else throw e
    }

    /** Planner events of an inclusive range of local dates (`YYYY-MM-DD`). */
    fun events(from: String, to: String): List<JsonObject> =
        (json("GET", "/v1/planner/events" + PawnHttp.query("from" to from, "to" to to), null)["data"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }.orEmpty()

    /** [session] is the recording of planner event [eventId]. */
    fun linkEvent(eventId: String, session: String) {
        json("POST", "/v1/planner/events/" + PawnHttp.enc(eventId) + "/link", buildJsonObject { put("session_id", session) })
    }

    /** Queue the agent run that writes the event's prep. */
    fun prepareEvent(eventId: String) {
        json("POST", "/v1/planner/events/" + PawnHttp.enc(eventId) + "/prep", JsonObject(emptyMap()))
    }

    /** What the last minute of a recording was about (`POST /v1/pawn/live/insights`). An empty [text] is refused with 422. */
    fun insights(text: String, summary: String = "", shown: List<String> = emptyList(), eventId: String = "", language: String = ""): LiveInsights =
        parseInsights(json("POST", "/v1/pawn/live/insights", buildJsonObject {
            put("text", text); put("summary", summary); put("shown", JsonArray(shown.map(::JsonPrimitive)))
            put("event_id", eventId); put("language", language)
        }))

    private fun json(method: String, path: String, body: JsonObject?): JsonObject = mapped { http.json(method, path, token, body) }

    private inline fun <T> mapped(block: () -> T): T = try {
        block()
    } catch (e: PawnServerException) {
        throw e
    } catch (e: HttpFailure) {
        throw PawnServerException(e.message.orEmpty(), e, e.code)
    } catch (e: IOException) {
        throw PawnServerException("connection lost: ${e.message}", e)
    }

    companion object {
        fun parseInsights(o: JsonObject) = LiveInsights(
            summary = o.str("summary").orEmpty(),
            topics = (o["topics"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) },
            cards = (o["cards"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { c ->
                LiveCard(c.str("kind") ?: "affirmation", c.str("text")?.takeIf(String::isNotBlank) ?: return@mapNotNull null, c.str("why").orEmpty(), c.str("quote").orEmpty())
            },
        )

        /** A `/v1/sessions/{id}/transcript` body: turns in order, text joined from their segments. */
        fun parseTranscript(o: JsonObject, session: String): SessionTranscript {
            val names = (o["speakers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .mapNotNull { sp -> sp.str("label")?.let { it to sp.str("name") } }.toMap()
            val turns = (o["turns"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { t ->
                val label = t.str("label") ?: "SPEAKER_00"
                val text = t.str("text") ?: (t["segments"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("text")?.trim() }
                    .filter { it.isNotEmpty() }.joinToString(" ")
                TranscriptTurn(label, names[label], t.str("start")?.toDoubleOrNull() ?: 0.0, t.str("end")?.toDoubleOrNull() ?: 0.0, text.trim())
            }.filter { it.text.isNotEmpty() }
            return SessionTranscript(
                o.str("session_id") ?: session, o.str("duration")?.toDoubleOrNull() ?: 0.0, turns, (o["files"] as? JsonArray)?.size ?: 0,
            )
        }

        /** A `POST /v1/assistants/drops` reply. */
        fun parseDrop(o: JsonObject): DropReceipt {
            val receipt = o["receipt"] as? JsonObject
            return DropReceipt(
                speak = o.str("speak").orEmpty().trim(),
                id = receipt?.str("id"),
                duplicate = receipt?.str("duplicate") == "true",
                remindAt = receipt?.str("remind_at"),
            )
        }

        /** A `POST /v1/pawn/voice/session` body (shared with the contract tests). */
        fun parseSession(o: JsonObject): VoiceSession {
            val conv = o.str("conversation") ?: throw PawnServerException("no conversation")
            return VoiceSession(
                conv,
                resumed = o.str("resumed") == "true",
                turns = o.str("turns")?.toIntOrNull() ?: 0,
                model = o.str("model")?.takeIf { it.isNotBlank() },
            )
        }

        /** Fold a `/v1/pawn/voice` SSE stream into a [VoiceAnswer] (shared with the contract tests). */
        fun readVoiceStream(reader: BufferedReader, access: String = "chat", onProgress: (String) -> Unit = {}): VoiceAnswer {
            var answer: VoiceAnswer? = null
            for ((event, data) in Sse.events(reader)) {
                when (event) {
                    "progress" -> data.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let(onProgress)
                    "answer" -> answer = VoiceAnswer(
                        text = data.str("content").orEmpty(),
                        access = data.str("access") ?: access,
                        controls = (data["controls"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                        display = data.str("display")?.trim()?.takeIf { it.isNotEmpty() },
                    )
                    "error" -> throw PawnServerException(data.str("message") ?: "error")
                    "done" -> return (answer ?: throw PawnServerException("no answer"))
                        .copy(runId = data.str("run_id"), model = data.str("model"))
                }
            }
            return answer ?: throw PawnServerException("no answer")
        }
    }
}
