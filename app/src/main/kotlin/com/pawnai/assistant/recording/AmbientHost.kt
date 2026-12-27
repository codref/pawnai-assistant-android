package com.pawnai.assistant.recording

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.MicCapture
import com.pawnai.assistant.audio.PeakMeter
import com.pawnai.assistant.edge.ChatMessage
import com.pawnai.assistant.edge.EdgeException
import com.pawnai.assistant.edge.EdgeRole
import com.pawnai.assistant.pawn
import com.pawnai.assistant.recorder.ChunkEncoder
import com.pawnai.assistant.recorder.InputGain
import com.pawnai.assistant.recorder.WavEncoder
import com.pawnai.assistant.recorder.ambient.AmbientCheck
import com.pawnai.assistant.recorder.ambient.AmbientChecker
import com.pawnai.assistant.recorder.ambient.AmbientMonitor
import com.pawnai.assistant.recorder.ambient.AmbientSettings
import com.pawnai.assistant.recorder.ambient.Candidate
import com.pawnai.assistant.sdk.AmbientCandidateInfo
import com.pawnai.assistant.sdk.AmbientControl
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.speech.vad.SileroVad
import com.pawnai.assistant.voice.VoiceOutput
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ambient recording on the phone: a low-priority [MicCapture] tap and Silero VAD feed an
 * [AmbientMonitor]; the coherence check runs on pawn-server (edge ASR, then `/edge/intent` or
 * `/edge/phrase` with the background model). [RecorderService] keeps the microphone while it is on.
 *
 * Pauses: a manual take closes the open candidate; a voice session (anything but Idle) or Pawn's own
 * voice playing anywhere ([VoiceOutput.audible]) only drops frames.
 */
class AmbientHost(private val app: AppContainer) : AmbientControl {
    private val prefs = app.getSharedPreferences("ambient", Context.MODE_PRIVATE)
    private val _on = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    /** The user's switch (persisted); the capture runs while it is on and the service could start. */
    val on: StateFlow<Boolean> = _on.asStateFlow()
    override val enabled: Boolean get() = _on.value
    /** Why the capture is not running although [on] (the microphone service was refused). */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** What ambient hears (after the gain; also while it drops frames for a pause), for the Console waveform. */
    val meter = PeakMeter()
    /** Ambient's input gain: the default from Settings → Recording when switched on, the card's knob moves it live. */
    val gain = InputGain(app.recorderSettings.gain.value)

    val settings = AmbientSettings(checkModel = prefs.getString(KEY_MODEL, "").orEmpty())

    val monitor: AmbientMonitor by lazy {
        AmbientMonitor(
            settings, { app.recorderSettings.config() }, File(app.filesDir, "recordings/ambient"), app.scope,
            ChunkEncoder { f, rate, pcm -> (if (f.extension == "wav") WavEncoder else FlacCodecEncoder).encode(f, rate, pcm) },
            checker(),
        )
    }

    private val lock = Mutex()
    private var tap: MicCapture? = null
    private var pump: Job? = null

    override suspend fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _on.value = on
        if (on) {
            if (!start()) throw RecorderException(RecorderException.Reason.NO_MIC, "the microphone service could not start")
        } else stop()
    }

    /** From the foreground (MainActivity): resume listening after a restart when the switch is on. */
    fun resumeIfEnabled() {
        if (_on.value && pump == null) app.scope.launch { start() }
    }

    private suspend fun start(): Boolean = lock.withLock {
        if (pump != null) return true
        val started = try {
            app.startForegroundService(Intent(app, RecorderService::class.java))
            true
        } catch (e: Exception) {
            Log.w(TAG, "recorder service: ${e.message}")
            false
        }
        if (!started) { _error.value = "The microphone service could not start (open the app and try again)."; return false }
        _error.value = null
        val m = monitor
        val t = MicCapture(MicCapture.RECORDER, MediaRecorder.AudioSource.MIC, capacity = 250).apply { effects = false }
        gain.reset(app.recorderSettings.gain.value)
        t.start()
        tap = t
        pump = app.scope.launch(Dispatchers.IO) {
            val vad = runCatching { SileroVad(app) }.onFailure { Log.w(TAG, "VAD: ${it.message}") }.getOrNull()
            try {
                var wasPaused = false
                while (isActive) {
                    val frame = gain.process(withTimeoutOrNull(500) { t.frames.receive() } ?: continue)
                    meter.push(frame)
                    val pause = pauseReason()
                    if (pause == null && wasPaused) vad?.reset()
                    wasPaused = pause != null
                    m.frame(frame, pause) { (vad?.prob(frame) ?: 0f) >= settings.vadThreshold }
                }
            } finally {
                vad?.close()
            }
        }
        Log.i(TAG, "ambient on")
        true
    }

    private suspend fun stop() = lock.withLock {
        tap?.stop(); tap = null
        pump?.cancel(); pump = null
        monitor.stop()
        if (!app.recorder.status.value.recording) {
            app.startService(Intent(app, RecorderService::class.java).setAction(RecorderService.ACTION_DONE))
        }
        Log.i(TAG, "ambient off")
    }

    private fun pauseReason(): String? = when {
        app.recorder.status.value.recording -> AmbientMonitor.MANUAL
        app.session.state.value !is SessionState.Idle -> AmbientMonitor.ASSISTANT
        // Pawn speaking outside a session (typed console, timers, bridge): don't record ourselves.
        VoiceOutput.audible() -> AmbientMonitor.ASSISTANT
        else -> null
    }

    /** For the Console card: why conversations can't be checked right now (edge ASR / LLM down), null = they can. */
    fun checkBlocker(): String? {
        val gate = app.brain.edge.gate
        return gate.unavailable(EdgeRole.ASR)?.let { "speech-to-text: $it" } ?: gate.unavailable(EdgeRole.LLM)?.let { "checker model: $it" }
    }

    /** The model judging conversations: the one set here, else the server's background model once known. */
    val checkModelName: String? get() = prefs.getString(KEY_MODEL, "").orEmpty().ifBlank { cachedModel.orEmpty() }.ifBlank { null }

    fun setCheckModel(model: String) {
        prefs.edit().putString(KEY_MODEL, model.trim()).apply()
        cachedModel = null
    }

    // -- AmbientControl -----------------------------------------------------------------------

    override fun current(): AmbientCandidateInfo? = monitor.current()?.info()
    override fun candidates(): List<AmbientCandidateInfo> = monitor.snapshot.value.candidates.map { it.info() }
    override fun discard(id: String) { monitor.discard(id) }
    override fun cut(): AmbientCandidateInfo? = monitor.cut()?.info()
    override val canUpload: Boolean get() = app.recorderSettings.config().hasS3()

    private fun Candidate.info() = AmbientCandidateInfo(id, state, label)

    // -- coherence check on pawn-server -------------------------------------------------------

    @Volatile private var cachedModel: String? = null

    private suspend fun model(): String? = withContext(Dispatchers.IO) {
        prefs.getString(KEY_MODEL, "").orEmpty().ifBlank {
            cachedModel ?: runCatching { app.brain.edge.models().background.orEmpty() }.getOrDefault("").also { if (it.isNotEmpty()) cachedModel = it }
        }.ifBlank { null }
    }

    private fun checker(): AmbientCheck {
        val inner = edgeChecker()
        return AmbientCheck { pcm, rate ->
            inner.check(pcm, rate).also { v ->
                Log.i(TAG, "check: coherent=${v.coherent} \"${v.title}\" ${v.reason}")
            }
        }
    }

    private fun edgeChecker(): AmbientCheck {
        val edge = app.brain.edge
        return AmbientChecker(
            transcribe = { pcm ->
                if (edge.gate.unavailable(EdgeRole.ASR) != null) null
                else edge.transcribe(pcm, null, app.language.allowed())?.text
            },
            judges = listOf(
                { text ->
                    withContext(Dispatchers.IO) {
                        if (edge.gate.unavailable(EdgeRole.LLM) != null) return@withContext null
                        try {
                            edge.client().intent(AmbientChecker.SYSTEM, text, AmbientChecker.SCHEMA, model()).content.also { edge.gate.ok(EdgeRole.LLM) }
                        } catch (e: EdgeException) {
                            Log.i(TAG, "check via edge intent failed: ${e.message}")
                            edge.gate.failed(EdgeRole.LLM, e)
                            null
                        }
                    }
                },
                { text ->
                    if (edge.gate.unavailable(EdgeRole.LLM) != null) null
                    else try {
                        edge.client().phrase(
                            listOf(ChatMessage("system", AmbientChecker.SYSTEM), ChatMessage("user", AmbientChecker.userPrompt(text))),
                            temperature = 0.0, maxTokens = 200, model = model(),
                        ).toList().joinToString("")
                    } catch (e: Exception) {
                        Log.i(TAG, "check via edge phrase failed: ${e.message}")
                        null
                    }
                },
            ),
        )
    }

    companion object {
        private const val TAG = "PawnAmbient"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODEL = "check_model"
    }
}
