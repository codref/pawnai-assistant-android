package com.pawnai.assistant.phonebridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What the phone tells pawn-server about the user right now (`POST /v1/devices/{id}/presence`).
 * The server routes `assistant_speak` / `assistant_timer` to the assistant with the freshest
 * `active` report (pawnai docs/ASSISTANTS.md).
 */
data class Presence(
    val state: State,
    val headset: Boolean? = null,
    val onCall: Boolean? = null,
    val inSession: Boolean? = null,
    val lastWakeAtMs: Long? = null,
) {
    enum class State(val wire: String) { ACTIVE("active"), IDLE("idle"), AWAY("away") }

    fun toJson(): JsonObject = buildJsonObject {
        put("state", state.wire)
        headset?.let { put("headset", it) }
        onCall?.let { put("on_call", it) }
        inSession?.let { put("in_session", it) }
        lastWakeAtMs?.let { put("last_wake_at", it) }
    }

    companion object {
        /** In a session (or on a call) → active; otherwise idle. Pure, so it is unit-tested. */
        fun of(inSession: Boolean, onCall: Boolean, headset: Boolean, lastWakeAtMs: Long?): Presence = Presence(
            state = if (inSession || onCall) State.ACTIVE else State.IDLE,
            headset = headset, onCall = onCall, inSession = inSession, lastWakeAtMs = lastWakeAtMs,
        )
    }
}

/**
 * The ~2 s that triggered a wake, labelled by what happened next, as pawnai-assistant's harvest
 * labels them: confirmed (a request followed), barge (heard over our own voice), false_wake (no
 * speech), unsure (speech but nothing understood).
 */
data class WakeClip(val label: String, val score: Float, val capturedAtMs: Long, val wav: ByteArray) {
    init { require(label in LABELS) { "unknown wake clip label $label" } }

    companion object {
        val LABELS = setOf("confirmed", "barge", "false_wake", "unsure", "near_miss")
    }

    override fun equals(other: Any?) = other is WakeClip && other.label == label && other.capturedAtMs == capturedAtMs
    override fun hashCode() = 31 * label.hashCode() + capturedAtMs.hashCode()
}

/** The wake model pawn-server serves (`GET /v1/assistants/wake/models/current`). */
data class WakeModelInfo(val version: String, val name: String, val sha256: String, val wakeThreshold: Float? = null) {
    val fileName get() = "$name.$version.onnx"
}

/** 16 kHz mono 16-bit PCM → a WAV file, for clip upload. */
object Wav {
    fun pcm16(samples: ShortArray, sampleRate: Int = 16_000): ByteArray {
        val data = samples.size * 2
        val out = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16).putShort(1.toShort()).putShort(1.toShort())
            .putInt(sampleRate).putInt(sampleRate * 2).putShort(2.toShort()).putShort(16.toShort())
        out.put("data".toByteArray()).putInt(data)
        for (s in samples) out.putShort(s)
        return out.array()
    }
}
