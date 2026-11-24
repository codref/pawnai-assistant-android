package com.pawnai.assistant.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.Lang
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Keeps the process in the foreground (microphone) for the duration of one voice session. */
class AssistantService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = (application as PawnApp).session
        if (intent?.action == ACTION_STOP) { session.stop(intent.getStringExtra("reason") ?: "service stop"); return START_NOT_STICKY }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (!session.running) {
            session.start(Lang.of(intent?.getStringExtra(EXTRA_LANG) ?: "it"))
            scope.launch {
                session.state.drop(1).first { it == SessionState.Idle }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Voice session", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, AssistantService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Pawn is listening")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "session"
        const val ACTION_STOP = "com.pawnai.assistant.session.STOP"
        const val EXTRA_LANG = "lang"

        fun start(context: Context, lang: Lang) =
            context.startForegroundService(Intent(context, AssistantService::class.java).putExtra(EXTRA_LANG, lang.code))

        fun stop(context: Context, reason: String = "service stop") =
            context.startService(Intent(context, AssistantService::class.java).setAction(ACTION_STOP).putExtra("reason", reason))
    }
}
