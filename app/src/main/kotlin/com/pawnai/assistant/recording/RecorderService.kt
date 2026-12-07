package com.pawnai.assistant.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the microphone while a take runs; the notification shows the elapsed time and Stop / Flush. */
class RecorderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as PawnApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DONE -> { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
            ACTION_STOP -> { app.scope.launch { runCatching { app.recorder.stop() } }; return START_NOT_STICKY }
            ACTION_FLUSH -> { app.scope.launch { runCatching { app.recorder.flush() } }; return START_NOT_STICKY }
        }
        startForeground(NOTIFICATION_ID, notification("starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        scope.launch {
            var last = ""
            app.recorder.status.collect { st ->
                if (!st.recording) return@collect
                val text = "%s · %02d:%02d · %d chunks%s".format(
                    st.label, (st.elapsedSec / 60).toInt(), (st.elapsedSec % 60).toInt(), st.chunks,
                    if (st.notes > 0) " · ${st.notes} notes" else "",
                ).let { line -> st.lastError?.let { "$line · ⚠" } ?: line }
                // Once a second at most: the elapsed time changes every 40 ms.
                if (text != last) { last = text; getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        fun action(label: String, act: String, code: Int) = Notification.Action.Builder(
            null, label, PendingIntent.getService(this, code, Intent(this, RecorderService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Pawn is recording")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action("Stop", ACTION_STOP, 1))
            .addAction(action("Save chunk", ACTION_FLUSH, 2))
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.pawnai.assistant.recording.STOP"
        const val ACTION_FLUSH = "com.pawnai.assistant.recording.FLUSH"
        const val ACTION_DONE = "com.pawnai.assistant.recording.DONE"
        private const val CHANNEL = "pawn-recording"
        private const val NOTIFICATION_ID = 41
    }
}
