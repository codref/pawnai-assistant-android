package com.pawnai.assistant.phonebridge

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** A live tool pawn-agent wants the phone to run (`GET …/commands/pending`). */
data class DeviceCommand(
    val id: String,
    val tool: String,
    val args: JsonObject = JsonObject(emptyMap()),
    /** True for actions that must be confirmed on the phone (e.g. `sms_send`). */
    val action: Boolean = false,
    val expiresAtMs: Long,
) {
    fun expired(nowMs: Long) = nowMs >= expiresAtMs
    fun arg(name: String): String? = (args[name] as? JsonPrimitive)?.contentOrNull

    companion object {
        fun fromJson(o: JsonObject): DeviceCommand? {
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return null
            val tool = (o["tool"] as? JsonPrimitive)?.contentOrNull ?: return null
            val expires = parseTime(o["expires_at"] as? JsonPrimitive) ?: return null
            return DeviceCommand(
                id, tool, o["args"] as? JsonObject ?: JsonObject(emptyMap()),
                (o["action"] as? JsonPrimitive)?.booleanOrNull ?: false, expires,
            )
        }

        /** Epoch millis, epoch seconds or ISO-8601 (naive = UTC), as the server accepts for `ts`. */
        fun parseTime(p: JsonPrimitive?): Long? {
            if (p == null) return null
            p.doubleOrNull?.takeIf { !p.isString }?.let { return if (it > 1e11) it.toLong() else (it * 1000).toLong() }
            val s = p.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
                ?: runCatching { LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        }
    }
}

/** What the phone answers (`POST …/commands/{cid}/result`). */
data class CommandResult(val status: Status, val result: JsonObject? = null, val message: String? = null) {
    enum class Status(val wire: String) { OK("ok"), DENIED("denied"), ERROR("error") }

    fun toJson(): JsonObject = buildJsonObject {
        put("status", status.wire)
        if (result != null) put("result", result)
        if (message != null) put("message", message)
    }

    companion object {
        fun ok(result: JsonObject? = null) = CommandResult(Status.OK, result)
        fun denied(message: String = "declined on the phone") = CommandResult(Status.DENIED, message = message)
        fun error(message: String) = CommandResult(Status.ERROR, message = message)
    }
}

/** Live tool names, as pawn-server knows them (also the `capabilities` the phone declares). */
object LiveTools {
    const val LOCATION_NOW = "location_now"
    const val STATUS_NOW = "status_now"
    const val SMS_SEND = "sms_send"
    const val NOTIFY = "notify"
    /** Say a sentence through the voice chain (pawnai docs/ASSISTANTS.md). */
    const val SPEAK = "speak"
    /** Start an in-app countdown: args `seconds`, `label?`. */
    const val TIMER_SET = "timer_set"
    /** Approve full voice access for another assistant (the laptop): an action, biometric first. */
    const val ACCESS_APPROVE = "access_approve"
    /** Play library items: args `queue` (tracks), `mode` replace | append, `say?` (pawnai docs/LIBRARY.md). */
    const val MEDIA_PLAY = "media_play"
    /** Control library playback: args `op` pause | resume | next | prev | seek | stop, `seconds` ("+30") for seek. */
    const val MEDIA_CONTROL = "media_control"
    val all = listOf(LOCATION_NOW, STATUS_NOW, NOTIFY, SMS_SEND, SPEAK, TIMER_SET, ACCESS_APPROVE, MEDIA_PLAY, MEDIA_CONTROL)
    /** Tools that always need an explicit confirmation on the phone, whatever the server says. */
    val actions = setOf(SMS_SEND, ACCESS_APPROVE)
}

/**
 * The phone side of the live tools. [confirm] asks the user on the phone (for actions), returning
 * true only on an explicit, authenticated yes; it may suspend until [deadlineMs].
 */
interface PhoneTools {
    /** Tools this phone will run right now (switch on + permission granted). */
    fun available(): Set<String>
    suspend fun confirm(command: DeviceCommand, deadlineMs: Long): Boolean
    suspend fun run(command: DeviceCommand): JsonObject?
}

/**
 * Runs one command with the safety rules: unknown/disabled tools are errors; expired commands are
 * skipped (null = do not answer, the server already gave up); actions need [PhoneTools.confirm] and
 * are re-checked for expiry AFTER the confirmation, so a stale SMS is never sent.
 */
class CommandRunner(private val tools: PhoneTools, private val now: () -> Long = System::currentTimeMillis) {
    suspend fun run(command: DeviceCommand): CommandResult? {
        if (command.expired(now())) return null
        if (command.tool !in tools.available()) return CommandResult.error("${command.tool} is not enabled on this phone")
        val isAction = command.action || command.tool in LiveTools.actions
        if (isAction) {
            val yes = try { tools.confirm(command, command.expiresAtMs) } catch (e: Exception) { false }
            if (command.expired(now())) return null
            if (!yes) return CommandResult.denied()
        }
        return try {
            CommandResult.ok(tools.run(command))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CommandResult.error(e.message ?: e.javaClass.simpleName)
        }
    }
}
