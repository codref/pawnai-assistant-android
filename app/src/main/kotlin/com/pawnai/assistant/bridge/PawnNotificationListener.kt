package com.pawnai.assistant.bridge

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.pawnai.assistant.pawn
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.PhoneEvent
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Notifications from the apps on the allow-list become `notification` events. Where the content
 * providers are not read (play flavor), the default SMS app's messages and missed-call notifications
 * stand in for the `sms` and `call` categories.
 */
class PawnNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        runCatching { handle(sbn) }.onFailure { Log.w("PhoneBridge", "notification capture failed", it) }
    }

    private fun handle(sbn: StatusBarNotification) {
        val bridge = pawn.bridge
        val state = bridge.settings.current
        if (!state.enabled || !state.registered) return
        val n = sbn.notification ?: return
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val kind = when {
            !FlavorBridge.READS_PROVIDERS && n.category == Notification.CATEGORY_MISSED_CALL -> EventKind.CALL
            !FlavorBridge.READS_PROVIDERS && sbn.packageName == Telephony.Sms.getDefaultSmsPackage(this) -> EventKind.SMS
            sbn.packageName in state.notificationPackages -> EventKind.NOTIFICATION
            else -> return
        }
        val payload = when (kind) {
            EventKind.CALL -> buildJsonObject { put("direction", "missed"); put("name", title); put("source", "notification") }
            EventKind.SMS -> buildJsonObject { put("direction", "received"); put("name", title); put("body", text); put("source", "notification") }
            else -> buildJsonObject {
                put("package", sbn.packageName); put("app", appLabel(sbn.packageName)); put("title", title); put("text", text)
                n.category?.let { put("category", it) }
            }
        }
        val event = PhoneEvent(kind, sbn.postTime, "notif:${sbn.key}:${sbn.postTime}", payload)
        if (bridge.record(event) && kind != EventKind.NOTIFICATION) BridgeWork.now(this)
    }

    private fun appLabel(pkg: String) = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    companion object {
        fun component(context: Context) = ComponentName(context, PawnNotificationListener::class.java)

        fun hasAccess(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component(context)) == true
    }
}
