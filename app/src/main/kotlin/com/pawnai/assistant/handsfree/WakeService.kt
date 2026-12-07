package com.pawnai.assistant.handsfree

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.util.Log
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.assist.PawnInteractionService
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.speech.wake.GatedWake
import com.pawnai.assistant.speech.wake.WakeWordDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/**
 * Hands-free: listens for "hey pawn" in a microphone foreground service and opens a voice session.
 *
 * The mic is handed over, never shared: the wake capture (VOICE_RECOGNITION, no call-mode
 * processing) runs only while no session is active; a session uses its own echo-cancelled
 * capture in communication mode. When the session ends, wake listening resumes.
 */
class WakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var capturing = false
    private var worker: Thread? = null
    private var wake: GatedWake? = null
    private lateinit var wakeLock: PowerManager.WakeLock
    private val app get() = application as PawnApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pawn:handsfree")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SESSION) { app.session.stop("notification: stop talking"); return START_NOT_STICKY }
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (wake == null) {
            wake = GatedWake(this)
            // Pause wake listening whenever a session (from any trigger) owns the microphone.
            scope.launch {
                // ...and while the diagnostics audio test is recording.
                combine(app.session.state.map { it == SessionState.Idle }, com.pawnai.assistant.audio.AudioTester.busy) { idle, test -> idle && !test }
                    .distinctUntilChanged().collectLatest { idle ->
                    when {
                        !idle -> stopCapture()
                        // Turned off by voice during the session: leave now that the mic is free.
                        !HandsFree.enabled(this@WakeService) -> { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                        else -> startCapture()
                    }
                }
            }
        }
        running = true
        return START_NOT_STICKY // a background restart could not reopen the mic anyway
    }

    @SuppressLint("MissingPermission")
    private fun startCapture() {
        if (capturing) return
        capturing = true
        wakeLock.acquire()
        val detector = wake ?: return
        worker = thread(name = "pawn-wake") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val chunk = WakeWordDetector.CHUNK
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, chunk * 2 * 4))
            detector.reset()
            try {
                rec.startRecording()
                val buf = ShortArray(chunk)
                while (capturing) {
                    var n = 0
                    while (n < chunk && capturing) { val r = rec.read(buf, n, chunk - n); if (r <= 0) break; n += r }
                    if (n < chunk) continue
                    app.link.ring.add(buf, n)
                    val score = detector.accept(buf) ?: continue
                    Log.i(TAG, "wake \"hey pawn\" score %.2f".format(score))
                    app.link.armClip(score)
                    capturing = false
                    scope.launch { onWake() }
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }
    }

    private fun stopCapture() {
        capturing = false
        worker?.join(500)
        worker = null
        if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
    }

    /** Screen on + Pawn is the assistant → show the overlay (which starts the session); else voice only. */
    private fun onWake() {
        stopCapture()
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        val assistant = PawnInteractionService.instance
        if (interactive && assistant != null) {
            assistant.showSession(android.os.Bundle(), 0)
        } else {
            app.session.start(app.language.prior())
        }
        // If no session actually started (overlay refused, mic busy), go back to listening.
        scope.launch {
            kotlinx.coroutines.delay(3000)
            if (!app.session.running) startCapture()
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Hands-free", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 3, Intent(this, WakeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val hush = PendingIntent.getService(this, 5, Intent(this, WakeService::class.java).setAction(ACTION_STOP_SESSION), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 4, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Pawn hands-free")
            .setContentText("Say \"hey pawn\"")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop talking", hush).build())
            .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        stopCapture()
        wake?.close(); wake = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PawnWake"
        private const val CHANNEL = "handsfree"
        private const val NOTIFICATION_ID = 7
        const val ACTION_STOP = "com.pawnai.assistant.handsfree.STOP"
        const val ACTION_STOP_SESSION = "com.pawnai.assistant.handsfree.STOP_SESSION"
        @Volatile var running = false
            private set
    }
}
