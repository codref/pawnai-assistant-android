package com.pawnai.assistant.bridge

import android.content.Context
import com.pawnai.assistant.phonebridge.EventKind

/**
 * Play flavor: no call-log / SMS content-provider access (restricted by Play policy). Calls and SMS
 * reach the bridge only as notifications, through [PawnNotificationListener].
 */
object FlavorBridge {
    const val READS_PROVIDERS = false

    /** Runtime permissions [kind] needs beyond notification-listener access. */
    fun permissionsFor(kind: EventKind): List<String> = emptyList()

    /** Whether [kind] needs notification-listener access in this flavor. */
    fun needsListener(kind: EventKind) = kind == EventKind.NOTIFICATION || kind == EventKind.CALL || kind == EventKind.SMS

    /** Sending SMS needs SEND_SMS, which Play restricts to default SMS apps. */
    const val CAN_SEND_SMS = false
    val smsSendPermissions: List<String> = emptyList()
    fun sendSms(context: Context, to: String, body: String): Unit = throw UnsupportedOperationException("sms_send is not available in this build")

    fun start(context: Context, bridge: PhoneBridge) {}
    fun stop(context: Context) {}
    fun scan(context: Context, bridge: PhoneBridge) {}
}
