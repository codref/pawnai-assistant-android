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
import com.pawnai.assistant.access.ActionConfirmations
import com.pawnai.assistant.phonebridge.DeviceCommand
import com.pawnai.assistant.phonebridge.LiveTools
import com.pawnai.assistant.phonebridge.PhoneTools
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Runs the live tools on this phone. Reads answer at once; `sms_send` only runs after the user
 * confirms the exact message on the phone ([ActionConfirmations]), which the server cannot bypass.
 */
class DeviceToolRunner(private val context: Context, private val settings: BridgeSettings) : PhoneTools {

    /** Runtime permissions [tool] needs. `sms_send` is impossible in the play flavor. */
    fun permissionsFor(tool: String): List<String> = when (tool) {
        LiveTools.LOCATION_NOW -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
        LiveTools.NOTIFY -> listOf(Manifest.permission.POST_NOTIFICATIONS)
        LiveTools.SMS_SEND -> FlavorBridge.smsSendPermissions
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
        else -> false // no other action is known: refuse
    }

    override suspend fun run(command: DeviceCommand): JsonObject? = when (command.tool) {
        LiveTools.LOCATION_NOW -> {
            val e = LocationSampler.sample(context) ?: error("no location fix (location off, or not allowed in the background)")
            JsonObject(e.payload + ("ts" to JsonPrimitive(e.ts)))
        }
        LiveTools.STATUS_NOW -> DeviceStatusSampler.sample(context, System.currentTimeMillis()).payload
        LiveTools.NOTIFY -> { notify(command.arg("title"), command.arg("text") ?: error("missing text")); null }
        LiveTools.SMS_SEND -> {
            val to = command.arg("to")?.takeIf { it.isNotBlank() } ?: error("missing recipient")
            val body = command.arg("body")?.takeIf { it.isNotBlank() } ?: error("missing text")
            FlavorBridge.sendSms(context, to, body)
            buildJsonObject { put("to", to); put("parts", body.length / 153 + 1) }
        }
        else -> error("unknown tool ${command.tool}")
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
    }
}
