package com.pawnai.assistant.bridge

import android.Manifest
import android.content.Context
import android.telephony.SmsManager
import com.pawnai.assistant.phonebridge.EventKind

/** Sideload flavor: call log and SMS are read straight from their content providers. */
object FlavorBridge {
    const val READS_PROVIDERS = true

    fun permissionsFor(kind: EventKind): List<String> = when (kind) {
        EventKind.CALL -> listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE)
        EventKind.SMS -> listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        else -> emptyList()
    }

    fun needsListener(kind: EventKind) = kind == EventKind.NOTIFICATION

    const val CAN_SEND_SMS = true
    val smsSendPermissions = listOf(Manifest.permission.SEND_SMS)

    /** Sends [body] to [to] (split into parts when long). Only called after the user confirmed it. */
    fun sendSms(context: Context, to: String, body: String) {
        val sms = context.getSystemService(SmsManager::class.java) ?: error("no SMS on this phone")
        val parts = sms.divideMessage(body)
        if (parts.size > 1) sms.sendMultipartTextMessage(to, null, parts, null, null) else sms.sendTextMessage(to, null, body, null, null)
    }

    private val collectors = listOf(CallLogCollector(), SmsCollector())

    fun start(context: Context, bridge: PhoneBridge) = collectors.forEach { it.start(context, bridge) }
    fun stop(context: Context) = collectors.forEach { it.stop(context) }
    fun scan(context: Context, bridge: PhoneBridge) = collectors.forEach { it.scan(context, bridge) }
}
