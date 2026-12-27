package com.pawnai.assistant.bridge

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.CallLog
import android.provider.Telephony
import android.util.Log
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.PhoneEvent
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Watches one content provider: a [ContentObserver] while the process lives, plus a delta scan
 * (`_id > last seen`) on every upload pass so changes made while the app was dead are not missed.
 * The first scan only records where "now" is: no history is backfilled.
 */
abstract class ProviderCollector(private val kind: EventKind, private val uri: Uri, private val permission: String) {
    private var observer: ContentObserver? = null

    @Synchronized fun start(context: Context, bridge: PhoneBridge) {
        if (!allowed(context, bridge)) { stop(context); return }
        if (observer != null) return
        val handler = Handler(thread.looper)
        observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (scan(context, bridge) > 0) BridgeWork.now(context)
            }
        }.also { obs ->
            runCatching { context.contentResolver.registerContentObserver(uri, true, obs) }.onFailure { observer = null }
        }
        handler.post { scan(context, bridge) } // set the starting cursor
    }

    @Synchronized fun stop(context: Context) {
        observer?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
        observer = null
    }

    /** Queues rows newer than the cursor. Returns how many were new. */
    @Synchronized fun scan(context: Context, bridge: PhoneBridge): Int {
        if (!allowed(context, bridge)) return 0
        val settings = bridge.settings
        val last = settings.cursor(kind.wire)
        return try {
            if (last < 0) {
                settings.setCursor(kind.wire, maxId(context))
                0
            } else {
                var max = last
                var added = 0
                context.contentResolver.query(uri, columns, query("_id > ?", arrayOf(last.toString()), "_id ASC", MAX_ROWS), null)?.use { c ->
                    var n = 0
                    while (n++ < MAX_ROWS && c.moveToNext()) {
                        val id = c.getLong(c.getColumnIndexOrThrow("_id"))
                        max = maxOf(max, id)
                        toEvent(c, id)?.let { if (bridge.record(it)) added++ }
                    }
                }
                if (max != last) settings.setCursor(kind.wire, max)
                added
            }
        } catch (e: Exception) {
            // Never take the app down from a collector: permission revoked, provider quirks, etc.
            Log.w("PhoneBridge", "${kind.wire} scan failed", e)
            0
        }
    }

    private fun allowed(context: Context, bridge: PhoneBridge) =
        bridge.settings.current.isOn(kind) && bridge.settings.current.registered &&
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun maxId(context: Context): Long =
        context.contentResolver.query(uri, arrayOf("_id"), query(null, null, "_id DESC", 1), null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        } ?: 0L

    /**
     * Query args as a Bundle: the call-log provider (Android 11+) rejects "LIMIT" inside the sort
     * order, so the limit goes in QUERY_ARG_LIMIT (providers that ignore it are capped by the reader).
     */
    private fun query(selection: String?, args: Array<String>?, sort: String, limit: Int) = Bundle().apply {
        if (selection != null) putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        if (args != null) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sort)
        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
    }

    protected abstract val columns: Array<String>
    protected abstract fun toEvent(c: Cursor, id: Long): PhoneEvent?

    protected fun Cursor.str(col: String): String? = getColumnIndex(col).takeIf { it >= 0 }?.let { if (isNull(it)) null else getString(it) }
    protected fun Cursor.long(col: String): Long = getColumnIndex(col).takeIf { it >= 0 }?.let { getLong(it) } ?: 0L
    protected fun Cursor.int(col: String): Int = getColumnIndex(col).takeIf { it >= 0 }?.let { getInt(it) } ?: 0

    companion object {
        private const val MAX_ROWS = 500
        private val thread by lazy { HandlerThread("bridge-collectors").apply { start() } }
    }
}

class CallLogCollector : ProviderCollector(EventKind.CALL, CallLog.Calls.CONTENT_URI, Manifest.permission.READ_CALL_LOG) {
    override val columns = arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)

    override fun toEvent(c: Cursor, id: Long): PhoneEvent {
        val direction = when (c.int(CallLog.Calls.TYPE)) {
            CallLog.Calls.INCOMING_TYPE -> "incoming"
            CallLog.Calls.OUTGOING_TYPE -> "outgoing"
            CallLog.Calls.MISSED_TYPE -> "missed"
            CallLog.Calls.REJECTED_TYPE -> "rejected"
            CallLog.Calls.BLOCKED_TYPE -> "blocked"
            CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
            else -> "call"
        }
        return PhoneEvent(
            EventKind.CALL, c.long(CallLog.Calls.DATE), "call:$id",
            buildJsonObject {
                put("direction", direction)
                c.str(CallLog.Calls.NUMBER)?.let { put("number", it) }
                c.str(CallLog.Calls.CACHED_NAME)?.let { put("name", it) }
                put("duration_s", c.long(CallLog.Calls.DURATION))
            },
        )
    }
}

class SmsCollector : ProviderCollector(EventKind.SMS, Telephony.Sms.CONTENT_URI, Manifest.permission.READ_SMS) {
    override val columns = arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE)

    override fun toEvent(c: Cursor, id: Long): PhoneEvent? {
        val direction = when (c.int(Telephony.Sms.TYPE)) {
            Telephony.Sms.MESSAGE_TYPE_INBOX -> "received"
            Telephony.Sms.MESSAGE_TYPE_SENT -> "sent"
            else -> return null // drafts, outbox, failed: not real messages yet
        }
        return PhoneEvent(
            EventKind.SMS, c.long(Telephony.Sms.DATE), "sms:$id",
            buildJsonObject {
                put("direction", direction)
                c.str(Telephony.Sms.ADDRESS)?.let { put("address", it) }
                put("body", c.str(Telephony.Sms.BODY).orEmpty())
            },
        )
    }
}
