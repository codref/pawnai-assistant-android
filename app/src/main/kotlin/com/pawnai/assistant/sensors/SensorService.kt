package com.pawnai.assistant.sensors

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.PlaceKind
import com.pawnai.assistant.sdk.SensorException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps location access while sensor recording is on (a location foreground service). The
 * notification shows the motion state and today's samples, with "Mark parking" and "Turn off".
 */
class SensorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as PawnApp
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DONE -> { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
            ACTION_OFF -> { app.scope.launch { runCatching { app.sensors.setEnabled(false) } }; return START_NOT_STICKY }
            ACTION_MARK_PARKING -> { markParking(); return START_NOT_STICKY }
        }
        if (!app.sensors.enabled) { stopSelf(); return START_NOT_STICKY }
        try {
            startForeground(NOTIFICATION_ID, notification("starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // A sticky restart from the background without "all the time" location: wait for the app.
            Log.w(TAG, "foreground refused: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        app.sensors.attached()
        if (!watching) {
            watching = true
            scope.launch {
                var last = ""
                app.sensors.status.collect { st ->
                    if (!st.running) return@collect
                    val text = listOfNotNull(
                        st.motion.wire + if (st.gps) " · gps" else "",
                        "${st.samples} samples today",
                        st.steps?.let { "$it steps" },
                    ).joinToString(" · ")
                    if (text != last) { last = text; getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) }
                }
            }
        }
        return START_STICKY
    }

    private fun markParking() {
        app.scope.launch(Dispatchers.Main) {
            val text = try {
                val m = app.sensors.mark(PlaceKind.PARKING)
                "Parking saved" + (m.address?.let { ": $it" } ?: "")
            } catch (e: SensorException) {
                if (e.reason == SensorException.Reason.NO_FIX) "No location fix: parking not saved" else "Parking not saved: ${e.reason}"
            }
            android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        app.sensors.logger.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sensor recording", NotificationManager.IMPORTANCE_LOW))
        fun action(label: String, act: String, code: Int) = Notification.Action.Builder(
            null, label, PendingIntent.getService(this, code, Intent(this, SensorService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Pawn sensor recording")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action("Mark parking", ACTION_MARK_PARKING, 1))
            .addAction(action("Turn off", ACTION_OFF, 2))
            .build()
    }

    companion object {
        const val ACTION_DONE = "com.pawnai.assistant.sensors.DONE"
        const val ACTION_OFF = "com.pawnai.assistant.sensors.OFF"
        const val ACTION_MARK_PARKING = "com.pawnai.assistant.sensors.MARK_PARKING"
        private const val TAG = "SensorService"
        private const val CHANNEL = "pawn-sensors"
        private const val NOTIFICATION_ID = 51
    }
}
