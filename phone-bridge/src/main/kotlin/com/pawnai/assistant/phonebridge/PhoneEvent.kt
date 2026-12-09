package com.pawnai.assistant.phonebridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** What the phone can share. The wire name doubles as the server-side category. Everything is opt-in. */
enum class EventKind(val wire: String) {
    CALL("call"), SMS("sms"), NOTIFICATION("notification"), LOCATION("location"), STATUS("status"),

    /** Sensor recording, one 15-minute summary per window (precise path, motion, steps). */
    TRACE("trace"),

    /** Sensor recording marks: parking spots and named places. */
    PLACE("place");

    companion object {
        fun of(wire: String): EventKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * One piece of phone context, as `POST /v1/devices/{id}/events` takes it. [ts] is epoch millis;
 * [dedupKey] makes re-uploads idempotent on the server; [text] is an optional searchable one-liner
 * (the server derives one from [payload] when it is absent).
 */
data class PhoneEvent(
    val kind: EventKind,
    val ts: Long,
    val dedupKey: String,
    val payload: JsonObject = JsonObject(emptyMap()),
    val text: String? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("kind", kind.wire)
        put("ts", ts)
        put("dedup_key", dedupKey)
        put("payload", payload)
        if (!text.isNullOrBlank()) put("text", text)
    }

    companion object {
        fun fromJson(o: JsonObject): PhoneEvent? {
            val kind = (o["kind"] as? JsonPrimitive)?.contentOrNull?.let(EventKind::of) ?: return null
            val ts = (o["ts"] as? JsonPrimitive)?.longOrNull ?: return null
            val key = (o["dedup_key"] as? JsonPrimitive)?.contentOrNull ?: return null
            return PhoneEvent(kind, ts, key, o["payload"] as? JsonObject ?: JsonObject(emptyMap()), (o["text"] as? JsonPrimitive)?.contentOrNull)
        }

        fun parse(s: String): PhoneEvent? = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()?.let(::fromJson)
    }
}

/** `POST /v1/devices/register` → the device id and its own token (shown once; store it encrypted). */
data class Registration(val deviceId: String, val deviceToken: String)

/** `POST …/events` result. [rejected] = kinds the server has not enabled for this device, malformed rows. */
data class IngestResult(val accepted: Int, val duplicates: Int, val rejected: Int = 0)
