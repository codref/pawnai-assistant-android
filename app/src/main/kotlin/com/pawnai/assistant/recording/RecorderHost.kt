package com.pawnai.assistant.recording

import android.content.Intent
import android.util.Log
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.audio.MicCapture
import com.pawnai.assistant.recorder.ChunkStatus
import com.pawnai.assistant.recorder.RecordingSession
import com.pawnai.assistant.recorder.RecordingSnapshot
import com.pawnai.assistant.recorder.SessionNameGenerator
import com.pawnai.assistant.recorder.WavEncoder
import com.pawnai.assistant.sdk.RecorderControl
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.sdk.RecorderException.Reason
import com.pawnai.assistant.sdk.RecorderStatus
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
import java.io.File

/**
 * The app's recorder: a [RecordingSession] fed from a [MicHub][com.pawnai.assistant.audio.MicHub] tap,
 * kept alive by [RecorderService] (a microphone foreground service with Stop / Flush in its
 * notification). Chunks go to `files/recordings/<label>/` and, when S3 is set up, to the bucket.
 */
class RecorderHost(private val app: PawnApp) : RecorderControl {
    private val _status = MutableStateFlow(RecorderStatus())
    override val status: StateFlow<RecorderStatus> = _status.asStateFlow()
    /** The full snapshot (chunk list, level) for the Console card and the settings page. */
    private val _snapshot = MutableStateFlow<RecordingSnapshot?>(null)
    val snapshot: StateFlow<RecordingSnapshot?> = _snapshot.asStateFlow()

    private val lock = Mutex()
    private var session: RecordingSession? = null
    private var capture: MicCapture? = null
    private var pump: Job? = null
    private var mirror: Job? = null

    override suspend fun start(name: String?): RecorderStatus = lock.withLock {
        if (session != null) throw RecorderException(Reason.ALREADY_RECORDING)
        val config = app.recorderSettings.config()
        val label = name?.let(SessionNameGenerator::normalize)?.takeIf { it.isNotEmpty() } ?: SessionNameGenerator.generate()
        if (!startService()) throw RecorderException(Reason.NO_MIC, "the microphone service could not start")
        val dir = File(app.filesDir, "recordings/$label")
        val s = RecordingSession(config, label, dir, app.scope, if (config.format == "wav") WavEncoder else FlacCodecEncoder)
        val tap = MicCapture(MicCapture.RECORDER, android.media.MediaRecorder.AudioSource.MIC, capacity = 250).apply { effects = false }
        s.start()
        tap.start()
        session = s
        capture = tap
        pump = app.scope.launch(Dispatchers.IO) {
            while (isActive) {
                val frame = withTimeoutOrNull(500) { tap.frames.receive() } ?: continue
                s.feed(frame)
            }
        }
        mirror = app.scope.launch { s.snapshot.collect { publish(it) } }
        Log.i(TAG, "recording $label (${config.format}, s3=${config.hasS3()})")
        _status.value
    }

    override suspend fun stop(): RecorderStatus = lock.withLock {
        val s = session ?: throw RecorderException(Reason.NOT_RECORDING)
        capture?.stop()
        pump?.cancel()
        val snap = s.stop()
        mirror?.cancel()
        publish(snap)
        session = null; capture = null; pump = null; mirror = null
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

    private fun publish(s: RecordingSnapshot) {
        _snapshot.value = s
        _status.value = RecorderStatus(
            recording = s.recording, label = s.label, elapsedSec = s.elapsedSec, chunks = s.chunks.size,
            uploaded = s.chunks.count { it.status == ChunkStatus.UPLOADED || it.status == ChunkStatus.QUEUED },
            notes = s.notes, lastError = s.lastError,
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

    companion object { private const val TAG = "PawnRecorder" }
}
