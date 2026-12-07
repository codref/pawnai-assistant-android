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
        if (intent?.action == ACTION_TAP) { session.button(SessionButton.TAP); return START_NOT_STICKY }
        startForeground(1, notification(session.conversational()), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (!session.running) {
            session.start(intent?.getStringExtra(EXTRA_LANG)?.let { Lang.of(it) } ?: (application as PawnApp).language.prior())
            scope.launch {
                session.state.drop(1).first { it == SessionState.Idle }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(conversation: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Voice session", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, AssistantService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (conversation) "Pawn conversation" else "Pawn is listening")
            .setContentIntent(open)
            .setOngoing(true)
        if (conversation) {
            val tap = PendingIntent.getService(this, 3, Intent(this, AssistantService::class.java).setAction(ACTION_TAP), PendingIntent.FLAG_IMMUTABLE)
            b.setContentText("Talk any time. Headset button: press = interrupt / talk, double press = end.")
            b.addAction(Notification.Action.Builder(null, "Talk / interrupt", tap).build())
            b.addAction(Notification.Action.Builder(null, "End", stop).build())
        } else {
            b.addAction(Notification.Action.Builder(null, "Stop", stop).build())
        }
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "session"
        const val ACTION_STOP = "com.pawnai.assistant.session.STOP"
        const val ACTION_TAP = "com.pawnai.assistant.session.TAP"
        const val EXTRA_LANG = "lang"

        fun start(context: Context, lang: Lang) =
            context.startForegroundService(Intent(context, AssistantService::class.java).putExtra(EXTRA_LANG, lang.code))

        fun stop(context: Context, reason: String = "service stop") =
            context.startService(Intent(context, AssistantService::class.java).setAction(ACTION_STOP).putExtra("reason", reason))
    }
}
