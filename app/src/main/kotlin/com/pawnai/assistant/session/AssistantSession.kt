package com.pawnai.assistant.session

import android.content.Context
import android.util.Log
import com.pawnai.assistant.AssistantBrain
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.audio.Earcons
import com.pawnai.assistant.audio.MicCapture
import com.pawnai.assistant.audio.SpeakerRoute
import com.pawnai.assistant.brain.Turn
import com.pawnai.assistant.sdk.BuiltinIntents
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.speech.stt.StreamingStt
import com.pawnai.assistant.speech.vad.Endpointer
import com.pawnai.assistant.speech.vad.SileroVad
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SessionState {
    data object Idle : SessionState
    /** [hearing] = the VAD currently detects speech; [followUp] = no wake word needed. */
    data class Listening(val partial: String = "", val hearing: Boolean = false, val followUp: Boolean = false) : SessionState
    data class Thinking(val text: String) : SessionState
    data class Speaking(val text: String) : SessionState
}

/**
 * One Speaker-mode voice session: listen → think → speak, with barge-in and follow-up turns.
 *
 * Audio design (docs/SPIKE-RESULTS.md): a single echo-cancelled capture (VOICE_COMMUNICATION in
 * communication mode on the loudspeaker) feeds Silero VAD for endpointing and barge-in, and the
 * on-device recognizer through a pipe. The VAD, not the recognizer, decides when speech starts
 * and ends.
 */
class AssistantSession(context: Context, private val brain: AssistantBrain, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val route = SpeakerRoute(app)
    private val capture = MicCapture()
    private val stt = StreamingStt(app)
    private val tts = com.pawnai.assistant.voice.VoiceOutput((app.applicationContext as com.pawnai.assistant.PawnApp).voices, (app.applicationContext as com.pawnai.assistant.PawnApp).voiceSettings, com.pawnai.assistant.audio.SpeakerRoute.attributes)
    private val vad by lazy { SileroVad(app) }
    private val endpointer = Endpointer()
    private var job: Job? = null
    /** The listen/speak loop runs VAD every 40 ms: give it its own urgent-audio thread. */
    private val audioDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); r.run() }, "pawn-session")
    }.asCoroutineDispatcher()

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state

    val running get() = job?.isActive == true

    fun start(lang: Lang) {
        if (running) return
        brain.llm?.prewarm()
        job = scope.launch(audioDispatcher) { run(lang) }
    }

    fun stop(reason: String = "stop()") {
        Log.i(TAG, "session stop requested: $reason")
        tts.stop()
        job?.cancel()
    }

    /** Wave a hand over the top of the phone (proximity sensor) to stop the session at once. */
    private val sensors = app.getSystemService(android.hardware.SensorManager::class.java)
    private val proximity = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY)
    private var proximityArmedAt = 0L
    private val wave = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            val near = e.values[0] < (proximity?.maximumRange ?: 5f)
            // Ignore the first reading (phone may already be face down / in a pocket at start).
            if (near && System.currentTimeMillis() - proximityArmedAt > 800) {
                stop("proximity wave")
            }
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }

    private suspend fun run(lang: Lang) {
        proximity?.let { proximityArmedAt = System.currentTimeMillis(); sensors.registerListener(wave, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL) }
        route.enter()
        tts.prewarm(lang)
        debugPcm = java.io.ByteArrayOutputStream()
        capture.start()
        try {
            withContext(Dispatchers.IO) { Earcons.listen() }
            drain()
            var noSpeechMs = FIRST_TURN_MS
            var followUp = false
            var preroll = emptyList<ShortArray>()
            while (true) {
                val heard = listen(lang, noSpeechMs, followUp, preroll) ?: break
                preroll = emptyList()
                _state.value = SessionState.Thinking(heard.text)
                val t0 = System.nanoTime()
                // A soft tick if the answer takes a while (LLM path, model still loading): a pause
                // must never sound like a hang.
                val cue = scope.launch(Dispatchers.IO) {
                    delay(THINKING_CUE_MS)
                    while (true) { Earcons.thinking(); delay(1200) }
                }
                val turn = try { brain.handle(heard.text, lang) } finally { cue.cancel() }
                val thinkMs = (System.nanoTime() - t0) / 1_000_000
                Log.i(TAG, "routed \"${heard.text}\" → ${turn.route} ${turn.invocation?.intentId ?: ""} in $thinkMs ms")
                val spoken = speak(turn, lang)
                brain.record(
                    TurnEntry(
                        heard.text, turn.route, turn.skillId, turn.invocation?.intentId, spoken.text, turn.result.card,
                        heard.endToTextMs + thinkMs, voice = true,
                    ),
                )
                Log.i(TAG, "turn: \"${heard.text}\" stt ${heard.endToTextMs} ms, brain $thinkMs ms, ${turn.route}")
                if (turn.invocation?.intentId == BuiltinIntents.CANCEL || turn.result.endSession) break
                if (spoken.bargeIn != null) {
                    preroll = spoken.bargeIn
                    noSpeechMs = FOLLOW_UP_MS
                    followUp = true
                    continue
                }
                noSpeechMs = if (brain.floorHolder != null) brain.floorListenMs else FOLLOW_UP_MS
                followUp = true
                withContext(Dispatchers.IO) { Earcons.followUp() }
                drain()
            }
            brain.floorTimedOut()
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                sensors.unregisterListener(wave)
                stt.cancel()
                tts.stop()
                capture.stop()
                saveDebugWav()
                runCatching { withContext(Dispatchers.IO) { Earcons.close() } }
                route.exit()
                _state.value = SessionState.Idle
            }
        }
    }

    private class Heard(val text: String, val endToTextMs: Long)

    /** Listen for one utterance. Null = nothing said before [noSpeechMs]. */
    /**
     * Listen for one utterance. Null = nothing said before [noSpeechMs].
     *
     * Hybrid endpointing (field test 2026-11-24: quiet or distant speech at −47…−52 dBFS gave Silero
     * only 0.36–0.49 while the recognizer transcribed it fine):
     * - speech has started when the VAD says so OR the recognizer has produced text;
     * - it has ended when the VAD reports the end of speech, OR the recognizer's text has not changed
     *   for [STABLE_TEXT_MS] while the VAD hears nothing;
     * - text the recognizer produced is never discarded on a timeout.
     */
    private suspend fun listen(lang: Lang, noSpeechMs: Long, followUp: Boolean, preroll: List<ShortArray>): Heard? {
        var attempts = 0
        while (attempts++ < 2) {
            _state.value = SessionState.Listening(followUp = followUp)
            endpointer.reset()
            vad.reset()
            stt.begin(lang)
            val partialJob = scope.launch { stt.partial.collect { p -> (_state.value as? SessionState.Listening)?.let { _state.value = it.copy(partial = p) } } }
            preroll.forEach { stt.write(it) }
            var vadStarted = preroll.isNotEmpty()
            val begin = System.currentTimeMillis()
            val deadline = begin + noSpeechMs
            var lastText = ""
            var lastTextAt = 0L
            var secFrames = 0; var secMaxDb = -120.0; var secMaxP = 0f
            suspend fun done(reason: String): Heard? {
                val t0 = System.nanoTime()
                val text = stt.finish()
                Log.i(TAG, "end of speech ($reason) after ${System.currentTimeMillis() - begin} ms: \"$text\"")
                return if (text.isNotBlank()) Heard(text, (System.nanoTime() - t0) / 1_000_000) else null
            }
            try {
                while (true) {
                    val now = System.currentTimeMillis()
                    val text = stt.partial.value
                    if (text != lastText) { lastText = text; lastTextAt = now }
                    val started = vadStarted || text.isNotBlank()
                    if (started && !vadStarted) (_state.value as? SessionState.Listening)?.takeIf { !it.hearing }?.let { _state.value = it.copy(hearing = true) }
                    // Recognizer-driven end: text stable and the VAD hears nothing.
                    if (text.isNotBlank() && !endpointer.inSpeech && now - lastTextAt > STABLE_TEXT_MS) return done("stable text")
                    if (now - begin > MAX_LISTEN_MS) return if (started) done("max length") else null
                    if (!started && now > deadline) return null

                    val frame = withTimeoutOrNull(200) { capture.frames.receive() } ?: continue
                    stt.write(frame)
                    debugPcm?.write(frame)
                    val p = vad.prob(frame)
                    secMaxP = maxOf(secMaxP, p); secMaxDb = maxOf(secMaxDb, dbfs(frame))
                    if (++secFrames == 25) {
                        Log.d(TAG, "listen: max %.1f dBFS, max speech prob %.2f, vad=$vadStarted, text=\"$text\"".format(secMaxDb, secMaxP))
                        secFrames = 0; secMaxDb = -120.0; secMaxP = 0f
                    }
                    when (endpointer.push(p)) {
                        Endpointer.Event.SPEECH_START -> {
                            vadStarted = true
                            (_state.value as? SessionState.Listening)?.let { _state.value = it.copy(hearing = true) }
                        }
                        Endpointer.Event.SPEECH_END -> {
                            // A pause mid-sentence: only end if the recognizer agrees nothing new is coming.
                            if (stt.partial.value.isNotBlank()) return done("vad end")
                        }
                        Endpointer.Event.MAX_LENGTH -> return done("vad max length")
                        Endpointer.Event.NONE -> {}
                    }
                }
            } finally {
                partialJob.cancel()
            }
        }
        return null
    }

    private class Spoken(val text: String, val bargeIn: List<ShortArray>?)

    /** Speak the reply; returns the frames that interrupted it if the user barged in. */
    private suspend fun speak(turn: Turn, lang: Lang): Spoken {
        val speech = turn.result.speech ?: return Spoken("", null)
        val text = StringBuilder()
        var lastUtterance: CompletableDeferred<Unit>? = null
        var queued = false
        val producer = scope.launch {
            var last: CompletableDeferred<Unit>? = null
            when (speech) {
                is Speech.Text -> { text.append(speech.text); _state.value = SessionState.Speaking(speech.text); last = tts.enqueue(speech.text, lang) }
                is Speech.Stream -> speech.sentences.collect { s ->
                    text.append(s).append(' '); _state.value = SessionState.Speaking(text.toString().trim()); last = tts.enqueue(s, lang)
                }
            }
            lastUtterance = last
            queued = true
        }
        drain()
        vad.reset()
        val recent = ArrayDeque<ShortArray>()
        var run = 0
        var frames = 0
        while (true) {
            if (queued && (lastUtterance?.isCompleted != false)) break
            val frame = withTimeoutOrNull(100) { capture.frames.receive() } ?: continue
            frames++
            recent.addLast(frame); if (recent.size > PREROLL_FRAMES) recent.removeFirst()
            // AEC removes our voice, so sustained speech here is the user. Ignore the first 200 ms
            // while the canceller converges on the new playback.
            run = if (vad.prob(frame) >= 0.5f && frames > 5) run + 1 else 0
            if (run >= BARGE_IN_FRAMES) {
                producer.cancel()
                tts.stop()
                Log.i(TAG, "barge-in after ${frames * 40} ms")
                return Spoken(text.toString().trim(), recent.toList())
            }
        }
        return Spoken(text.toString().trim(), null)
    }

    /** Debug: raw session audio → files/session_last.wav (overwritten each session). */
    private var debugPcm: java.io.ByteArrayOutputStream? = null
    private fun java.io.ByteArrayOutputStream.write(frame: ShortArray) {
        val b = ByteArray(frame.size * 2)
        for (i in frame.indices) { b[2 * i] = frame[i].toByte(); b[2 * i + 1] = (frame[i].toInt() shr 8).toByte() }
        write(b, 0, b.size)
    }
    private fun saveDebugWav() {
        val data = debugPcm?.toByteArray() ?: return
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray()); put("fmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size)
        }.array()
        runCatching { java.io.File(app.getExternalFilesDir(null), "session_last.wav").writeBytes(h + data) }
    }
    private fun dbfs(f: ShortArray): Double {
        var sum = 0.0
        for (v in f) { val x = v / 32768.0; sum += x * x }
        val rms = kotlin.math.sqrt(sum / f.size)
        return if (rms < 1e-6) -120.0 else 20 * kotlin.math.log10(rms)
    }

    private fun drain() { while (capture.frames.tryReceive().isSuccess) { /* discard */ } }

    fun shutdown() { stop(); tts.shutdown() }

    companion object {
        private const val TAG = "PawnSession"
        const val FIRST_TURN_MS = 7000L
        const val FOLLOW_UP_MS = 4500L
        const val BARGE_IN_FRAMES = 4 // 160 ms of speech
        const val PREROLL_FRAMES = 15 // 600 ms
        const val THINKING_CUE_MS = 700L
        const val STABLE_TEXT_MS = 1100L
        const val MAX_LISTEN_MS = 20_000L
    }
}
