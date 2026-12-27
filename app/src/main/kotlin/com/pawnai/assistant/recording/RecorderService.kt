package com.pawnai.assistant.recording

import android.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.pawn
import com.pawnai.assistant.recorder.ambient.AmbientMonitor
import com.pawnai.assistant.recorder.ambient.AmbientSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the microphone while a take runs or ambient listening is on. The notification shows the take
 * (elapsed time, Stop / Flush) or the ambient state (Turn off).
 */
class RecorderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = pawn

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DONE -> {
                // The take ended: stay while ambient listening still needs the microphone.
                if (!app.ambient.on.value) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                return START_NOT_STICKY
            }
            ACTION_AMBIENT_OFF -> { app.scope.launch { runCatching { app.ambient.setEnabled(false) } }; return START_NOT_STICKY }
            ACTION_STOP -> { app.scope.launch { runCatching { app.recorder.stop() } }; return START_NOT_STICKY }
            ACTION_FLUSH -> { app.scope.launch { runCatching { app.recorder.flush() } }; return START_NOT_STICKY }
        }
        startForeground(NOTIFICATION_ID, notification("starting…", recording = app.recorder.status.value.recording), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (watching) return START_NOT_STICKY
        watching = true
        scope.launch {
            var last = ""
            combine(app.recorder.status, app.ambient.on, app.ambient.monitor.snapshot) { st, amb, snap -> Triple(st, amb, snap) }.collect { (st, amb, snap) ->
                val text = if (st.recording) "%s · %02d:%02d · %d chunks%s".format(
                    st.label, (st.elapsedSec / 60).toInt(), (st.elapsedSec % 60).toInt(), st.chunks,
                    if (st.notes > 0) " · ${st.notes} notes" else "",
                ).let { line -> st.lastError?.let { "$line · ⚠" } ?: line }
                else if (amb) ambientLine(snap) else return@collect
                // Once a second at most: the elapsed time changes every 40 ms.
                val key = "${st.recording}|$text"
                if (key != last) { last = key; getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text, st.recording)) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private var watching = false

    private fun ambientLine(s: AmbientSnapshot): String = when {
        s.paused == AmbientMonitor.ASSISTANT -> "paused while we talk"
        s.current != null -> "conversation · ${s.current?.state}"
        else -> "listening for conversations"
    }

    private fun notification(text: String, recording: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        fun action(label: String, act: String, code: Int) = Notification.Action.Builder(
            null, label, PendingIntent.getService(this, code, Intent(this, RecorderService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_btn_speak_now)
            .setContentTitle(if (recording) "Pawn is recording" else "Pawn ambient listening")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .apply {
                if (recording) {
                    addAction(action("Stop", ACTION_STOP, 1))
                    addAction(action("Save chunk", ACTION_FLUSH, 2))
                } else addAction(action("Turn off", ACTION_AMBIENT_OFF, 3))
            }
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.pawnai.assistant.recording.STOP"
        const val ACTION_FLUSH = "com.pawnai.assistant.recording.FLUSH"
        const val ACTION_DONE = "com.pawnai.assistant.recording.DONE"
        const val ACTION_AMBIENT_OFF = "com.pawnai.assistant.recording.AMBIENT_OFF"
        private const val CHANNEL = "pawn-recording"
        private const val NOTIFICATION_ID = 41
    }
}
