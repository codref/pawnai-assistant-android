package com.pawnai.assistant.bridge

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.access.ActionConfirmations
import com.pawnai.assistant.phonebridge.DeviceCommand
import com.pawnai.assistant.phonebridge.LiveTools
import com.pawnai.assistant.phonebridge.PhoneTools
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch

/**
 * Runs the live tools on this phone. Reads answer at once; `sms_send` only runs after the user
 * confirms the exact message on the phone ([ActionConfirmations]), which the server cannot bypass.
 * `access_approve` (the laptop asking for full pawn access) needs the same biometric confirmation;
 * `speak` and `timer_set` let pawn-agent reach the user through this phone's in-app timer / TTS.
 */
class DeviceToolRunner(private val context: Context, private val settings: BridgeSettings) : PhoneTools {

    /** Runtime permissions [tool] needs. `sms_send` is impossible in the play flavor. */
    fun permissionsFor(tool: String): List<String> = when (tool) {
        LiveTools.LOCATION_NOW -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
        LiveTools.NOTIFY -> listOf(Manifest.permission.POST_NOTIFICATIONS)
        LiveTools.SMS_SEND -> FlavorBridge.smsSendPermissions
        LiveTools.ACCESS_APPROVE -> listOf(Manifest.permission.POST_NOTIFICATIONS) // the prompt may come as a notification
        else -> emptyList()
    }

    fun supported(tool: String) = tool != LiveTools.SMS_SEND || FlavorBridge.CAN_SEND_SMS

    fun permitted(tool: String) = supported(tool) &&
        permissionsFor(tool).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun available(): Set<String> {
        val s = settings.current
        if (!s.enabled || !s.registered) return emptySet()
        return s.liveTools.filter { it in LiveTools.all && permitted(it) }.toSet()
    }

    override suspend fun confirm(command: DeviceCommand, deadlineMs: Long): Boolean = when (command.tool) {
        LiveTools.SMS_SEND -> ActionConfirmations.ask(
            context,
            title = "Send an SMS?",
            subject = "To: ${command.arg("to").orEmpty()}",
            body = command.arg("body").orEmpty(),
            confirmLabel = "Send",
            deadlineMs = deadlineMs,
        )
        LiveTools.ACCESS_APPROVE -> {
            val who = command.arg("requester")?.takeIf { it.isNotBlank() } ?: "Another assistant"
            val minutes = command.arg("minutes")?.toIntOrNull() ?: 15
            ActionConfirmations.ask(
                context,
                title = "Allow full access?",
                subject = "$who asks for full pawn access",
                body = "For $minutes minutes pawn can use its tools (sessions, notes, messages) from $who.",
                confirmLabel = "Allow",
                deadlineMs = deadlineMs,
            )
        }
        else -> false // no other action is known: refuse
    }

    override suspend fun run(command: DeviceCommand): JsonObject? = when (command.tool) {
        LiveTools.LOCATION_NOW -> {
            val e = LocationSampler.sample(context) ?: error("no location fix (location off, or not allowed in the background)")
            JsonObject(e.payload + ("ts" to JsonPrimitive(e.ts)))
        }
        LiveTools.STATUS_NOW -> DeviceStatusSampler.sample(context, System.currentTimeMillis()).payload
        LiveTools.NOTIFY -> { notify(command.arg("title"), command.arg("text") ?: error("missing text")); null }
        LiveTools.SPEAK -> { speak(command.arg("text")?.takeIf { it.isNotBlank() } ?: error("missing text")); null }
        LiveTools.TIMER_SET -> {
            val seconds = command.arg("seconds")?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 } ?: error("seconds must be a positive number")
            val label = command.arg("label")?.takeIf { it.isNotBlank() }
            val app = context.applicationContext as PawnApp
            val t = app.timers.start(seconds, label) ?: error("could not start timer")
            buildJsonObject { put("seconds", seconds); put("id", t.id); put("label", t.label) }
        }
        LiveTools.ACCESS_APPROVE -> null // confirmed above; the server records the grant
        LiveTools.MEDIA_PLAY -> mediaPlay(command)
        LiveTools.MEDIA_CONTROL -> mediaControl(command)
        LiveTools.SMS_SEND -> {
            val to = command.arg("to")?.takeIf { it.isNotBlank() } ?: error("missing recipient")
            val body = command.arg("body")?.takeIf { it.isNotBlank() } ?: error("missing text")
            FlavorBridge.sendSms(context, to, body)
            buildJsonObject { put("to", to); put("parts", body.length / 153 + 1) }
        }
        else -> error("unknown tool ${command.tool}")
    }

    /** Library items pushed by pawn-server (pawnai docs/LIBRARY.md): play now, then say what it is. */
    private suspend fun mediaPlay(command: DeviceCommand): JsonObject {
        val app = context.applicationContext as PawnApp
        val queue = com.pawnai.assistant.skills.media.MediaWire.queue(command.args["queue"], app.bridgeClient::mediaUrl)
        if (queue.isEmpty()) error("empty queue")
        val mode = command.arg("mode")?.takeIf { it == "append" } ?: "replace"
        app.playback.playQueue(queue, append = mode == "append")
        command.arg("say")?.trim()?.takeIf { it.isNotEmpty() }?.let { say ->
            app.scope.launch { runCatching { app.playback.duckedWhile { speak(say) } } }
        }
        return buildJsonObject { put("queued", queue.size); put("mode", mode) }
    }

    private suspend fun mediaControl(command: DeviceCommand): JsonObject {
        val player = (context.applicationContext as PawnApp).playback
        val op = command.arg("op").orEmpty()
        if (op == "resume" && !player.state.value.playing) {
            // Nothing loaded here (app restarted, player stopped elsewhere): resume where the server
            // says the user was, as the local "riprendi" does.
            val app = context.applicationContext as PawnApp
            val got = com.pawnai.assistant.playback.AndroidMediaLibrary(app).resolve(emptyMap(), guessLang(""))
            if (got.queue.isEmpty()) error("nothing to resume")
            player.playQueue(got.queue)
            return buildJsonObject { put("op", op); put("queued", got.queue.size) }
        }
        if (!player.state.value.playing && op != "stop") error("nothing is playing")
        when (op) {
            "pause" -> player.pause()
            "resume" -> player.resume()
            "next" -> player.next()
            "prev" -> player.prev()
            "seek" -> {
                val (value, relative) = com.pawnai.assistant.skills.media.MediaWire.seek(command.arg("seconds").orEmpty()) ?: error("bad seconds")
                if (relative) player.seekBy(value.toInt()) else player.seekTo(value)
            }
            "stop" -> player.stop()
            else -> error("unknown op $op")
        }
        return buildJsonObject { put("op", op) }
    }

    /** Through the user's voice chain, on the assistant audio path; returns once it was heard. */
    private suspend fun speak(text: String) {
        val app = context.applicationContext as PawnApp
        val out = com.pawnai.assistant.voice.VoiceOutput(
            app.voices, app.voiceSettings,
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        try {
            kotlinx.coroutines.withTimeoutOrNull(SPEAK_MAX_MS) { out.enqueue(text, guessLang(text)).await() }
        } finally {
            out.shutdown()
        }
    }

    private fun guessLang(text: String): Lang {
        val allowed = (context.applicationContext as com.pawnai.assistant.PawnApp).language.allowed()
        com.pawnai.assistant.sdk.Languages.guessFromText(text, allowed.map { it.code }).first?.let { return Lang.of(it) }
        val words = text.lowercase().split(Regex("[^a-zàèéìòù']+")).toSet()
        val en = words.count { it in EN_HINTS }
        return if (en > words.count { it in IT_HINTS }) Lang.EN else Lang.IT
    }

    private fun notify(title: String?, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Messages from Pawn", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            context, 11, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title?.takeIf { it.isNotBlank() } ?: "Pawn")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFY_BASE + (System.currentTimeMillis() % 1000).toInt(), n)
    }

    companion object {
        private const val CHANNEL = "pawn-messages"
        private const val NOTIFY_BASE = 3000
        private const val SPEAK_MAX_MS = 30_000L
        private val EN_HINTS = setOf("the", "is", "your", "you", "and", "it", "to", "are", "of", "timer", "time")
        private val IT_HINTS = setOf("il", "la", "è", "di", "che", "e", "un", "una", "per", "ti", "sono")
    }
}
