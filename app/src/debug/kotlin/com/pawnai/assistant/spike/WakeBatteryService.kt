package com.pawnai.assistant.spike

import android.R
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import com.pawnai.assistant.speech.vad.SileroVad
import com.pawnai.assistant.speech.wake.WakeWordDetector
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Battery/CPU cost of always-on "hey pawn", measured as a microphone foreground service.
 * Cycles OFF → FULL → GATED every [phaseMinutes] so the three states see the same conditions;
 * the cost is the difference in average battery current between states.
 *  - OFF:   no capture (baseline: service alive, screen as the user left it)
 *  - FULL:  openWakeWord on every 80 ms chunk
 *  - GATED: loudness pre-check (>6 dB over the tracked noise floor) → Silero VAD → wake inference
 *           only while speech is present (+1.5 s
 *           hangover), replaying the last 320 ms on gate open so the start of "hey" is not lost
 * Rows go to files/battery_*.csv every 5 s.
 */
class WakeBatteryService : Service() {
    private enum class Phase { OFF, FULL, GATED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var phase = Phase.OFF
    @Volatile private var chunks = 0L
    @Volatile private var inferred = 0L
    @Volatile private var detections = 0
    @Volatile private var inferNanos = 0L
    @Volatile private var vadChunks = 0L
    private var audioJob: Job? = null
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val minutes = intent?.getIntExtra("minutes", 60) ?: 60
        val phaseMinutes = intent?.getIntExtra("phase", 4) ?: 4
        startForeground(1, notification("Measuring wake-word battery cost ($minutes min)"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pawn:wake")
        scope.launch { runTest(minutes, phaseMinutes) }
        return START_NOT_STICKY
    }

    private suspend fun runTest(minutes: Int, phaseMinutes: Int) {
        val bm = getSystemService(BatteryManager::class.java)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val csv = File(getExternalFilesDir(null), "battery_$stamp.csv")
        csv.writeText("t_s,phase,current_ua,charge_uah,charging,cpu_ms,chunks,inferred,infer_ms,vad_chunks,detections,screen_on\n")
        SpikeLog.i("== Wake battery test: $minutes min, phases of $phaseMinutes min → ${csv.name} ==")
        val detector = WakeWordDetector(this, backend = WakeWordDetector.Backend.XNNPACK)
        val pm = getSystemService(PowerManager::class.java)
        val start = System.currentTimeMillis()
        val phases = Phase.entries
        val sums = mutableMapOf<Phase, MutableList<Long>>()
        val cpuAt = mutableMapOf<Phase, Long>()
        var lastCpu = Process.getElapsedCpuTime()
        var current = -1
        while (scope.isActive) {
            val elapsedMs = System.currentTimeMillis() - start
            if (elapsedMs >= minutes * 60_000L) break
            val idx = ((elapsedMs / (phaseMinutes * 60_000L)) % phases.size).toInt()
            if (idx != current) {
                current = idx
                setPhase(phases[idx], detector)
                SpikeLog.i("phase → ${phases[idx]} at ${elapsedMs / 1000} s")
                getSystemService(NotificationManager::class.java).notify(1, notification(
                    "Phase ${phases[idx]} · ${elapsedMs / 60000}/$minutes min · wakes: $detections",
                ))
            }
            delay(5000)
            val cur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            val charge = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            val cpu = Process.getElapsedCpuTime()
            cpuAt[phase] = (cpuAt[phase] ?: 0) + (cpu - lastCpu); lastCpu = cpu
            // skip the first 20 s of each phase: currents settle after state changes
            val inPhaseMs = (System.currentTimeMillis() - start) % (phaseMinutes * 60_000L)
            if (inPhaseMs > 20_000) sums.getOrPut(phase) { mutableListOf() } += cur
            csv.appendText("${(System.currentTimeMillis() - start) / 1000},$phase,$cur,$charge,${bm.isCharging},$cpu,$chunks,$inferred,${inferNanos / 1_000_000},$vadChunks,$detections,${pm.isInteractive}\n")
        }
        setPhase(Phase.OFF, detector)
        detector.close()
        SpikeLog.i("== Wake battery summary ==")
        for (p in phases) {
            val l = sums[p].orEmpty()
            if (l.isEmpty()) continue
            SpikeLog.i("%s: mean current %.1f mA over %d samples, process CPU %.1f s".format(p, l.average() / 1000.0, l.size, (cpuAt[p] ?: 0) / 1000.0))
        }
        SpikeLog.i("VAD ran on %d chunks, %.2f ms each".format(vadChunks, (vad?.nanos ?: 0) / 1e6 / maxOf(1, vadChunks)))
        SpikeLog.i("chunks %d, inferred %d (%.0f%%), mean inference %.1f ms, detections %d".format(
            chunks, inferred, if (chunks > 0) inferred * 100.0 / chunks else 0.0,
            if (inferred > 0) inferNanos / 1e6 / inferred else 0.0, detections))
        SpikeLog.i("== done ==")
        stopSelf()
    }

    private fun setPhase(p: Phase, detector: WakeWordDetector) {
        audioJob?.cancel()
        audioJob = null
        if (wakeLock.isHeld) wakeLock.release()
        phase = p
        if (p == Phase.OFF) return
        wakeLock.acquire(60 * 60_000L)
        audioJob = scope.launch(Dispatchers.IO) {
            val self = coroutineContext.job
            capture(detector, gated = p == Phase.GATED) { self.isActive }
        }
    }

    @SuppressLint("MissingPermission")
    private fun capture(detector: WakeWordDetector, gated: Boolean, running: () -> Boolean) {
        val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, WakeWordDetector.CHUNK * 2 * 4))
        val buf = ShortArray(WakeWordDetector.CHUNK)
        val backlog = ArrayDeque<ShortArray>()
        var openUntil = 0L
        var floor = -60.0
        var lastHit = 0L
        val vad = vad ?: SileroVad(this).also { vad = it }
        vad.reset()
        detector.reset()
        rec.startRecording()
        try {
            while (running()) {
                var n = 0
                while (n < buf.size) { val r = rec.read(buf, n, buf.size - n); if (r <= 0) break; n += r }
                if (n < buf.size) continue
                chunks++
                val now = System.currentTimeMillis()
                if (gated) {
                    val wasOpen = now <= openUntil
                    val db = Pcm.dbfs(buf, n)
                    floor = if (db < floor) db else floor + 0.05
                    val loud = db > floor + 6
                    if (loud) vadChunks++
                    if (loud && vad.prob(buf, n) > 0.5f) {
                        if (!wasOpen) while (backlog.isNotEmpty()) feed(detector, backlog.removeFirst())
                        openUntil = now + 1500
                    }
                    if (now > openUntil) {
                        backlog.addLast(buf.copyOf()); if (backlog.size > 4) backlog.removeFirst()
                        continue
                    }
                }
                val score = feed(detector, buf)
                if (score >= 0.75f && now - lastHit > 2000) {
                    lastHit = now
                    detections++
                    SpikeLog.i("WAKE \"hey pawn\" score %.2f (phase $phase)".format(score))
                    runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_ACK, 150) }
                }
            }
        } finally {
            rec.stop(); rec.release()
        }
    }

    private var vad: SileroVad? = null

    private fun feed(detector: WakeWordDetector, chunk: ShortArray): Float {
        val t0 = System.nanoTime()
        val score = detector.accept(chunk) ?: 0f
        inferNanos += System.nanoTime() - t0
        inferred++
        return score
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("probe", "Probes", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "probe")
            .setSmallIcon(R.drawable.ic_btn_speak_now)
            .setContentTitle("Pawn spike")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.pawnai.assistant.spike.STOP"
    }
}
