package com.pawnai.assistant.recording

import android.content.Intent
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.MicCapture
import com.pawnai.assistant.audio.PeakMeter
import com.pawnai.assistant.recorder.ChunkStatus
import com.pawnai.assistant.recorder.InputGain
import com.pawnai.assistant.recorder.RecorderConfig
import com.pawnai.assistant.recorder.RecordingSession
import com.pawnai.assistant.recorder.RecordingSnapshot
import com.pawnai.assistant.recorder.SessionNameGenerator
import com.pawnai.assistant.recorder.TakeHistory
import com.pawnai.assistant.recorder.TakeRecord
import com.pawnai.assistant.recorder.WavEncoder
import com.pawnai.assistant.sdk.RecorderControl
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.sdk.RecorderException.Reason
import com.pawnai.assistant.sdk.RecorderStatus
import com.pawnai.assistant.sdk.TakeOptions
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app's recorder: a [RecordingSession] fed from a [MicHub][com.pawnai.assistant.audio.MicHub] tap,
 * kept alive by [RecorderService] (a microphone foreground service with Stop / Flush in its
 * notification). Chunks go to `files/recordings/<label>/` and, when S3 is set up, to the bucket.
 */
class RecorderHost(private val app: AppContainer) : RecorderControl {
    private val _status = MutableStateFlow(RecorderStatus())
    override val status: StateFlow<RecorderStatus> = _status.asStateFlow()
    /** The full snapshot (chunk list, level) for the Console card and the settings page. */
    private val _snapshot = MutableStateFlow<RecordingSnapshot?>(null)
    val snapshot: StateFlow<RecordingSnapshot?> = _snapshot.asStateFlow()
    /** Input envelope of the take (after the gain), for the Console waveform. */
    val meter = PeakMeter()
    /** The take's input gain: starts from the default in Settings → Recording, the card's knob moves it live. */
    val gain = InputGain(app.recorderSettings.gain.value)
    /** Every take recorded on this phone. */
    val history = TakeHistory(File(app.filesDir, "recordings/history.json"))

    private val lock = Mutex()
    private var session: RecordingSession? = null
    private var capture: MicCapture? = null
    private var pump: Job? = null
    private var mirror: Job? = null
    private var recordTake: ((RecordingSnapshot) -> Unit)? = null

    override suspend fun start(name: String?): RecorderStatus = start(name, TakeOptions())

    override suspend fun start(name: String?, options: TakeOptions): RecorderStatus = lock.withLock {
        if (session != null) throw RecorderException(Reason.ALREADY_RECORDING)
        val config = takeConfig(app.recorderSettings.config(), options, app.recorderSettings.live.value)
        val label = name?.let(SessionNameGenerator::normalize)?.takeIf { it.isNotEmpty() } ?: SessionNameGenerator.generate()
        if (!startService()) throw RecorderException(Reason.NO_MIC, "the microphone service could not start")
        val dir = File(app.filesDir, "recordings/$label")
        val s = RecordingSession(config, label, dir, app.scope, if (config.format == "wav") WavEncoder else FlacCodecEncoder)
        val tap = MicCapture(MicCapture.RECORDER, MediaRecorder.AudioSource.MIC, capacity = 250).apply { effects = false }
        meter.reset()
        gain.reset(app.recorderSettings.gain.value)
        val startedAt = System.currentTimeMillis()
        val gainLabel = gain.setting.value.label()
        fun record(snap: RecordingSnapshot) = history.upsert(TakeRecord.of(snap, startedAt, gainLabel, dir.path))
        s.start()
        app.insights.begin()
        tap.start()
        session = s
        capture = tap
        record(s.snapshot.value)
        recordTake = ::record
        pump = app.scope.launch(Dispatchers.IO) {
            while (isActive) {
                val frame = withTimeoutOrNull(500) { tap.frames.receive() } ?: continue
                val boosted = gain.process(frame)
                meter.push(boosted)
                s.feed(boosted)
                app.insights.feed(boosted)
            }
        }
        // The session updates its snapshot on every 40 ms frame (elapsed time, level): pass those on at most
        // 4 times a second, anything else (chunks, notes, errors) at once. The waveform reads [meter] itself.
        mirror = app.scope.launch {
            var last = 0L
            s.snapshot.collect { snap ->
                val prev = _snapshot.value
                val now = SystemClock.elapsedRealtime()
                val structural = prev == null || snap.chunks != prev.chunks || snap.notes != prev.notes ||
                    snap.lastError != prev.lastError || snap.recording != prev.recording || snap.published != prev.published
                if (structural && prev != null) record(snap)
                if (structural || now - last >= 250) { last = now; publish(snap) }
            }
        }
        Log.i(TAG, "recording $label (${config.format}, s3=${config.hasS3()}, ${config.publishMode}, ${config.chunkSeconds}s)")
        _status.value
    }

    override suspend fun stop(): RecorderStatus = lock.withLock {
        val s = session ?: throw RecorderException(Reason.NOT_RECORDING)
        capture?.stop()
        pump?.cancel()
        app.insights.end()
        val snap = s.stop()
        mirror?.cancel()
        publish(snap)
        recordTake?.invoke(snap)
        session = null; capture = null; pump = null; mirror = null; recordTake = null
        app.startService(Intent(app, RecorderService::class.java).setAction(RecorderService.ACTION_DONE))
        Log.i(TAG, "stopped ${snap.label}: ${snap.chunks.size} chunks, published=${snap.published}, error=${snap.lastError}")
        _status.value
    }

    override suspend fun flush() {
        (session ?: throw RecorderException(Reason.NOT_RECORDING)).flush()
    }

    override suspend fun note(text: String) {
        (session ?: throw RecorderException(Reason.NOT_RECORDING)).note(text)
    }

    /** Forget a finished take (the Console card's ✕). */
    fun dismiss() {
        if (session == null) { _snapshot.value = null; app.insights.drop() }
    }

    private fun publish(s: RecordingSnapshot) {
        _snapshot.value = s
        _status.value = RecorderStatus(
            recording = s.recording, label = s.label, elapsedSec = s.elapsedSec, chunks = s.chunks.size,
            uploaded = s.chunks.count { it.status == ChunkStatus.UPLOADED || it.status == ChunkStatus.QUEUED },
            notes = s.notes, lastError = s.lastError, live = s.live,
        )
    }

    private fun startService(): Boolean = try {
        app.startForegroundService(Intent(app, RecorderService::class.java))
        true
    } catch (e: Exception) {
        // Android refuses a microphone service started from the background.
        Log.w(TAG, "recorder service: ${e.message}")
        false
    }

    companion object {
        private const val TAG = "PawnRecorder"

        /** Per-take options over the settings: a live take (asked, or by default) cuts at the live chunk length. */
        fun takeConfig(base: RecorderConfig, options: TakeOptions, live: RecorderSettings.Live): RecorderConfig {
            val isLive = options.live ?: live.byDefault
            return base.forTake(isLive, options.chunkSeconds ?: if (isLive) live.chunkSeconds else null)
        }
    }
}
