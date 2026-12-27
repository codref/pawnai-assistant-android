package com.pawnai.assistant.access

import android.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Per-action confirmation for things pawn-agent asks the phone to DO (send an SMS…). Unlike
 * [PhoneAccess] it grants nothing beyond this one action: the user sees the exact action in
 * [ActionConfirmActivity] and must confirm it with biometrics / the screen lock.
 */
object ActionConfirmations {
    data class Request(val title: String, val subject: String, val body: String, val confirmLabel: String, val deadlineMs: Long) {
        internal val answer = CompletableDeferred<Boolean>()
    }

    private val pending = ConcurrentHashMap<String, Request>()
    internal fun get(id: String): Request? = pending[id]

    /** True only on an explicit, authenticated yes before [deadlineMs]; false on deny, error or timeout. */
    suspend fun ask(context: Context, title: String, subject: String, body: String, confirmLabel: String, deadlineMs: Long): Boolean {
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        val req = Request(title, subject, body, confirmLabel, deadlineMs)
        pending[id] = req
        val intent = Intent(app, ActionConfirmActivity::class.java)
            .putExtra(ActionConfirmActivity.EXTRA_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // Direct start when Android allows it; otherwise (background) the full-screen notification opens it.
        runCatching { app.startActivity(intent) }.onFailure { Log.w(TAG, "direct start refused: $it") }
        notifyPrompt(app, intent, title, subject, deadlineMs)
        return try {
            withTimeoutOrNull((deadlineMs - System.currentTimeMillis()).coerceAtLeast(0)) { req.answer.await() } ?: false
        } finally {
            pending.remove(id)
            app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            ActionConfirmActivity.closeStale(id)
        }
    }

    private fun notifyPrompt(app: Context, intent: Intent, title: String, subject: String, deadlineMs: Long) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Action confirmations", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(app, 8, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_lock_lock)
            .setContentTitle("Pawn: $title")
            .setContentText("$subject · tap to review")
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setCategory(Notification.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter((deadlineMs - System.currentTimeMillis()).coerceAtLeast(1000))
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    private const val TAG = "PawnAction"
    private const val CHANNEL = "action-confirm"
    private const val NOTIFICATION_ID = 8
}
