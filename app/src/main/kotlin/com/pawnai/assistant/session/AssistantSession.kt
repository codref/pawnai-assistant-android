package com.pawnai.assistant.session

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Process
import android.util.Log
import com.pawnai.assistant.AssistantBrain
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.access.AccessEvent
import com.pawnai.assistant.access.PhoneAccess
import com.pawnai.assistant.audio.AudioRoutes
import com.pawnai.assistant.audio.Earcons
import com.pawnai.assistant.audio.MicCapture
import com.pawnai.assistant.audio.RoutePlan
import com.pawnai.assistant.audio.SpeakerRoute
import com.pawnai.assistant.brain.Turn
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.BuiltinIntents
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Languages
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.Text
import com.pawnai.assistant.speech.stt.StreamingStt
import com.pawnai.assistant.speech.vad.Endpointer
import com.pawnai.assistant.speech.vad.SileroVad
import com.pawnai.assistant.speech.vad.VoiceLevel
import com.pawnai.assistant.voice.VoiceOutput
import java.util.concurrent.Executors
import kotlin.math.log10
import kotlin.math.round
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SessionState {
    data object Idle : SessionState
    /** [hearing] = the VAD currently detects speech; [followUp] = no wake word needed; [telling] = Pawn is only taking it in. */
    data class Listening(val partial: String = "", val hearing: Boolean = false, val followUp: Boolean = false, val telling: Boolean = false) : SessionState
    data class Thinking(val text: String) : SessionState
    data class Speaking(val text: String) : SessionState
    /** A phone call holds the audio; the conversation resumes when it ends. */
    data object Paused : SessionState
}

/** One-shot visual cues for the presence core: [LISTEN] a listen window opened, [BARGE] the reply was cut off. */
enum class CoreCue { LISTEN, BARGE }

/** How the current session runs: [conversation] = Headphones-style continuous talk; [route] = audio route label. */
data class SessionInfo(val conversation: Boolean, val route: String)

/** Headset / notification button actions. */
enum class SessionButton { TAP, END }

/**
 * One voice session: listen → think → speak, with barge-in and follow-up turns.
 *
 * Two styles (docs/PLAN.md §1):
 * - Speaker (command) style: a first turn, short follow-up windows, then the session ends.
 * - Conversation style (Headphones mode, or forced): no wake word between turns, the recognizer only
 *   opens when the VAD hears speech, a pawn-server conversation holds the floor from the start, and
 *   the session lasts until "abbiamo finito", the headset button, the headset going away or
 *   [CONVERSATION_FOLLOW_UP_MS] of silence after a reply. A phone call pauses it (mic and speaker released) and it
 *   resumes when the call ends, unless the call lasts over [CALL_PAUSE_MAX_MS].
 *
 * Audio design (docs/SPIKE-RESULTS.md): a single echo-cancelled capture (VOICE_COMMUNICATION in
 * communication mode on the loudspeaker) feeds Silero VAD for endpointing and barge-in, and the
 * on-device recognizer through a pipe. The VAD, not the recognizer, decides when speech starts
 * and ends; it hears the microphone at the level of your voice ([VoiceLevel]).
 *
 * Nobody is cut off for talking long: past [PIECE_MS] the utterance goes on in pieces, each transcribed
 * while the next one is being said, and all of them make one turn.
 */
class AssistantSession(context: Context, private val brain: AssistantBrain, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val pawnApp = app.pawn
    private val routes get() = pawnApp.audioRoutes
    private val capture = MicCapture()
    private val stt = StreamingStt(app)
    private val tts = VoiceOutput(pawnApp.voices, pawnApp.voiceSettings, SpeakerRoute.attributes)
    private val vad by lazy { SileroVad(app) }
    private val endpointer = Endpointer()
    /** How loud the user's voice is on each route's microphone; learned while the app lives. */
    private val levels = mutableMapOf<String, VoiceLevel>()
    private var voice = VoiceLevel()

    /** One frame through the detector, at the level of the user's voice. */
    private fun detect(frame: ShortArray): Float {
        val p = vad.prob(frame, gain = voice.gain)
        voice.hear(frame, speech = endpointer.inSpeech && p >= endpointer.startAt)
        return p
    }
    private var job: Job? = null
    /** The listen/speak loop runs VAD every 40 ms: give it its own urgent-audio thread. */
    private val audioDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); r.run() }, "pawn-session")
    }.asCoroutineDispatcher()

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state
    private val _info = MutableStateFlow<SessionInfo?>(null)
    /** Style and route of the running session; null when idle. */
    val info: StateFlow<SessionInfo?> = _info

    /** Mic loudness 0..1 ((dBFS + 60) / 50, quantized to 1/50) for the presence core; 0 when idle. */
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level
    private val _cues = MutableSharedFlow<CoreCue>(extraBufferCapacity = 4)
    val cues: SharedFlow<CoreCue> = _cues

    private fun meter(frame: ShortArray) {
        _level.value = coreLevel(dbfs(frame))
    }

    /** Set by the headset/notification button: stop talking and/or listen now. */
    @Volatile private var tapped = false

    /** Would a session started now be conversation style? (for the notification) */
    fun conversational(): Boolean = routes.conversational(pawnApp.sessionPrefs.mode.value)

    fun button(b: SessionButton) {
        Log.i(TAG, "button $b in ${_state.value::class.simpleName}")
        when (b) {
            SessionButton.END -> stop("button")
            SessionButton.TAP -> tapped = true
        }
    }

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

    /** Speak a proactive line (timer fired, etc.) into the current session's TTS queue. */
    fun announce(text: String, lang: Lang) {
        if (!running || text.isBlank()) return
        scope.launch { tts.enqueue(text, lang) }
    }

    /** Wave a hand over the top of the phone (proximity sensor) to stop the session at once. */
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private var proximityArmedAt = 0L
    private val wave = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val near = e.values[0] < (proximity?.maximumRange ?: 5f)
            // Ignore the first reading (phone may already be face down / in a pocket at start).
            if (near && System.currentTimeMillis() - proximityArmedAt > 800) {
                stop("proximity wave")
            }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private suspend fun run(lang: Lang) {
        val conversation = conversational()
        val plan = routes.plan(pawnApp.sessionPrefs.btPhoneMic.value)
        _info.value = SessionInfo(conversation, plan.label)
        Log.i(TAG, "session start: ${if (conversation) "conversation" else "speaker"} on ${plan.label}")
        voice = levels.getOrPut(plan.label) { VoiceLevel() }
        val headset = plan.headset != null
        pawnApp.link.reportPresence(inSession = true, headset = headset) // pawn-server speaks here now
        // The proximity wave would fire in a pocket: Speaker style only.
        if (!conversation) proximity?.let { proximityArmedAt = System.currentTimeMillis(); sensors.registerListener(wave, it, SensorManager.SENSOR_DELAY_NORMAL) }
        // A call takes audio focus for a while: a conversation pauses and resumes after it; a
        // Speaker-style session (one quick command) just ends. Losing focus for good always ends it.
        val callHolds = MutableStateFlow(false)
        routes.enter(plan) { change ->
            when (change) {
                AudioRoutes.FocusChange.LOST -> stop("audio focus lost")
                AudioRoutes.FocusChange.PAUSED -> if (conversation) callHolds.value = true else stop("audio focus lost (call?)")
                AudioRoutes.FocusChange.BACK -> callHolds.value = false
            }
        }
        tts.attributes = plan.playback
        tts.preferredDevice = routes.output(plan)
        tts.prewarm(lang)
        brain.edge.warm() // load the server models this session will use, while the user starts talking
        dump.start()
        capture.gainDb = pawnApp.sessionPrefs.gainFor(plan); capture.start(plan.captureSource, routes.mic(plan))
        val unplugged = plan.headset?.let { h -> scope.launch { routes.connected.first { list -> list.none { it.id == h.id } }; stop("headset disconnected") } }
        val buttons = if (conversation) HeadsetButtons(app, ::button).also { it.open() } else null
        val talking = conversation && brain.beginConversation()
        // Tell the user how an unlock attempt (started by "sblocca le sessioni") ended.
        val accessNews = scope.launch {
            pawnApp.access.events.collect { e ->
                val it = lang == Lang.IT
                val say = when (e) {
                    AccessEvent.Granted ->
                        if (it) "Sbloccato. Si richiude dopo ${PhoneAccess.UNLOCK_MINUTES} minuti di inattività." else "Unlocked. It locks again after ${PhoneAccess.UNLOCK_MINUTES} idle minutes."
                    is AccessEvent.Denied -> if (it) "Sblocco annullato." else "Unlock cancelled."
                }
                tts.enqueue(say, lang)
            }
        }
        tapped = false
        try {
            withContext(Dispatchers.IO) { Earcons.listen() }
            drain()
            var resumed = false
            while (true) {
                // Run turns until the session ends (true) or a call pauses it (false).
                val ended = coroutineScope {
                    val turnsDone = async { turns(lang, conversation, plan, resumed); true }
                    val paused = async { callHolds.first { it }; false }
                    select<Boolean> {
                        turnsDone.onAwait { it }
                        paused.onAwait { it }
                    }.also { coroutineContext.cancelChildren() }
                }
                if (ended) break
                // A call: let go of the speaker and the mic (the call owns the audio mode now), and
                // keep the conversation, the floor and full access.
                Log.i(TAG, "session paused: call")
                _state.value = SessionState.Paused
                _level.value = 0f
                pawnApp.link.reportPresence(inSession = true, onCall = true, headset = headset)
                stt.cancel()
                tts.stop()
                capture.stop()
                buttons?.active(false) // the headset button belongs to the call now
                val back = withTimeoutOrNull(CALL_PAUSE_MAX_MS) { callHolds.first { !it } }
                if (back == null) { Log.i(TAG, "session end: call lasted over ${CALL_PAUSE_MAX_MS / 60_000} min"); break }
                Log.i(TAG, "session resumed after the call")
                pawnApp.link.reportPresence(inSession = true, headset = headset)
                delay(RESUME_SETTLE_MS) // the call path is still being torn down
                routes.apply(plan)
                capture.gainDb = pawnApp.sessionPrefs.gainFor(plan); capture.start(plan.captureSource, routes.mic(plan))
                buttons?.active(true)
                tapped = false
                withTimeoutOrNull(RESUME_CUE_MAX_MS) { tts.enqueue(if (lang == Lang.IT) "Eccomi, riprendiamo." else "I'm back, go on.", lang).await() }
                drain()
                resumed = true
            }
            brain.floorTimedOut()
        } finally {
            withContext(NonCancellable) {
                sensors.unregisterListener(wave)
                unplugged?.cancel()
                accessNews.cancel()
                buttons?.close()
                if (talking) brain.endConversation()
                stt.cancel()
                tts.stop()
                capture.stop()
                dump.save()
                runCatching { withContext(Dispatchers.IO) { Earcons.close() } }
                routes.exit()
                pawnApp.link.resolveClip("false_wake") // no-op when a request already confirmed the wake
                pawnApp.link.reportPresence(inSession = false)
                _info.value = null
                _level.value = 0f
                _state.value = SessionState.Idle
            }
        }
    }

    /** The turn loop. Returns when the session should end; cancelled when a call pauses it. */
    private suspend fun turns(startLang: Lang, conversation: Boolean, plan: RoutePlan, resumed: Boolean) {
        // The language can change mid-session ("parla in inglese"): listen and answer in the new one.
        var lang = startLang
        pawnApp.language.tracker.inConversation = { brain.floorHolder != null }
        var noSpeechMs = FIRST_TURN_MS
        var followUp = resumed
        var preroll = emptyList<ShortArray>()
        var hushed = false
        while (true) {
            val heard = if (conversation && preroll.isEmpty()) {
                // Wait for speech (or a button tap) without holding a recognizer session open.
                // After a reply only a short window: nobody talking back means the exchange is over.
                val window = if (!followUp) FIRST_TURN_MS else if (brain.floorHolder != null) brain.floorListenMs else CONVERSATION_FOLLOW_UP_MS
                val onset = awaitSpeech(window)
                if (onset == null) null else listen(lang, FOLLOW_UP_MS, true, onset) ?: continue
            } else {
                val said = listen(lang, noSpeechMs, followUp, preroll)
                if (said == null && conversation) { preroll = emptyList(); followUp = true; continue }
                said
            }
            preroll = emptyList()
            if (heard == null) {
                // Silence. Whoever holds the floor may have something to say about it ("È tutto?").
                val story = brain.told
                val turn = thinking(story) { brain.silence(lang) } ?: run { Log.i(TAG, "session end: silence"); null } ?: break
                val spoken = speak(turn, lang, plan)
                brain.record(TurnEntry("", turn.route, turn.skillId, null, spoken.text, turn.result.card, 0, voice = true))
                if (turn.result.endSession) { Log.i(TAG, "session end: requested by ${turn.skillId}"); break }
                followUp = true
                preroll = spoken.bargeIn.orEmpty()
                hushed = spoken.bargeIn != null
                noSpeechMs = if (brain.floorHolder != null) brain.floorListenMs else FOLLOW_UP_MS
                if (!conversation && spoken.bargeIn == null) withContext(Dispatchers.IO) { Earcons.followUp() }
                if (spoken.bargeIn == null) drain()
                continue
            }
            if (heard.text.isNotBlank()) pawnApp.link.resolveClip("confirmed") // the wake led to a request
            // On-device recognition hears the language it was started in: that is the turn's language.
            if (heard.text.isNotBlank()) lang = pawnApp.language.commit(heard.lang ?: lang, heard.langProb, heard.short, heard.text)
            if (conversation && hushed && isHush(heard.text)) {
                // "stop" / "basta" said over the reply: it was meant to silence Pawn, not end the talk.
                Log.i(TAG, "hush: \"${heard.text}\"")
                hushed = false; followUp = true
                continue
            }
            hushed = false
            val t0 = System.nanoTime()
            val turn = thinking(heard.text) { brain.handle(heard.text, lang) }
            val thinkMs = (System.nanoTime() - t0) / 1_000_000
            Log.i(TAG, "routed \"${heard.text}\" → ${turn.route} ${turn.invocation?.intentId ?: ""} in $thinkMs ms")
            lang = brain.replyLang(turn, lang)
            val spoken = speak(turn, lang, plan)
            brain.record(
                TurnEntry(
                    heard.text, turn.route, turn.skillId, turn.invocation?.intentId, spoken.text, turn.result.card,
                    heard.endToTextMs + thinkMs, voice = true,
                ),
            )
            Log.i(TAG, "turn: \"${heard.text}\" stt ${heard.endToTextMs} ms, brain $thinkMs ms, ${turn.route}")
            if (turn.invocation?.intentId == BuiltinIntents.CANCEL) { Log.i(TAG, "session end: cancel"); break }
            if (turn.result.endSession) {
                // In a conversation, an "end" on a reply the user talked over is overruled: they are still talking.
                if (conversation && spoken.bargeIn != null) Log.i(TAG, "ignoring end-of-session from ${turn.skillId}: user barged in")
                else { Log.i(TAG, "session end: requested by ${turn.skillId}"); break }
            }
            followUp = true
            if (spoken.bargeIn != null) {
                preroll = spoken.bargeIn
                hushed = true
                noSpeechMs = FOLLOW_UP_MS
                continue
            }
            noSpeechMs = if (brain.floorHolder != null) brain.floorListenMs else FOLLOW_UP_MS
            // Taking in a story: not a sound, and what was said meanwhile is part of it.
            if (turn.result.speech == null && brain.telling) continue
            if (conversation) { drain(); continue } // no beep between turns of a conversation
            withContext(Dispatchers.IO) { Earcons.followUp() }
            drain()
        }
    }

    /** Run [work] with the core thinking about [text]. */
    private suspend fun <T> thinking(text: String, work: suspend () -> T): T {
        if (!brain.telling) _state.value = SessionState.Thinking(text)
        // A soft tick if the answer takes a while (LLM path, model still loading): a pause
        // must never sound like a hang.
        val cue = scope.launch(Dispatchers.IO) {
            delay(THINKING_CUE_MS)
            _state.value = SessionState.Thinking(text)
            while (true) { Earcons.thinking(); delay(1200) }
        }
        return try { work() } finally { cue.cancel() }
    }

    /**
     * Conversation style: wait up to [timeoutMs] for the VAD to hear speech, keeping the last
     * [PREROLL_FRAMES] as the onset for the recognizer. A button tap returns at once (push-to-talk).
     * Null = nobody spoke.
     */
    private suspend fun awaitSpeech(timeoutMs: Long): List<ShortArray>? {
        _state.value = SessionState.Listening(followUp = true, telling = brain.telling)
        endpointer.reset()
        vad.reset()
        val ring = ArrayDeque<ShortArray>()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (tapped) { tapped = false; withContext(Dispatchers.IO) { Earcons.listen() }; drain(); return listOf(ShortArray(MicCapture.FRAME)) }
            val frame = withTimeoutOrNull(200) { capture.frames.receive() } ?: continue
            dump.push(frame)
            meter(frame)
            ring.addLast(frame); if (ring.size > PREROLL_FRAMES) ring.removeFirst()
            if (endpointer.push(detect(frame)) == Endpointer.Event.SPEECH_START) {
                (_state.value as? SessionState.Listening)?.let { _state.value = it.copy(hearing = true) }
                return ring.toList()
            }
        }
        Log.i(TAG, "conversation idle for ${timeoutMs / 1000} s")
        return null
    }

    private fun isHush(text: String): Boolean =
        Text.normalize(text) in HUSH

    /** [lang]/[langProb]: the language the recognizer reported (remote ASR), null when it was the one asked for. */
    private class Heard(val text: String, val endToTextMs: Long, val lang: Lang? = null, val langProb: Double = 1.0, val short: Boolean = false)

    /**
     * Listen for one utterance. Null = nothing said before [noSpeechMs].
     *
     * Hybrid endpointing (field test 2026-11-24: quiet or distant speech at −47…−52 dBFS gave Silero
     * only 0.36–0.49 while the recognizer transcribed it fine):
     * - speech has started when the VAD says so OR the recognizer has produced text;
     * - it has ended when the VAD reports the end of speech, OR the recognizer's text has not changed
     *   for [STABLE_TEXT_MS] while the VAD hears nothing;
     * - text the recognizer produced is never discarded on a timeout.
     *
     * An utterance past [PIECE_MS] continues in pieces, cut where the voice dips; so does one the
     * phone's recognizer gave up on halfway.
     */
    private suspend fun listen(lang: Lang, noSpeechMs: Long, followUp: Boolean, preroll: List<ShortArray>): Heard? {
        _state.value = SessionState.Listening(followUp = followUp, telling = brain.telling)
        _cues.tryEmit(CoreCue.LISTEN)
        endpointer.reset()
        vad.reset()
        stt.begin(lang)
        // Remote recognition (Settings → Brain) gets the audio itself; keep it.
        val remote = brain.edge.asrFirst()
        var pcm = ArrayList<ShortArray>(preroll)
        val pieces = ArrayList<Deferred<Heard?>>()
        val before = StringBuilder() // the phone's words for the pieces already cut
        fun words(partial: String) = "$before $partial".trim()
        val partialJob = scope.launch { stt.partial.collect { p -> (_state.value as? SessionState.Listening)?.let { _state.value = it.copy(partial = words(p)) } } }
        preroll.forEach { stt.write(it) }
        // A real onset (VAD pre-roll) means speech has started; a single silent frame is a button tap.
        var vadStarted = preroll.size > 1
        val begin = System.currentTimeMillis()
        val deadline = begin + noSpeechMs
        var pieceAt = begin
        var voiced = preroll.size > 1 // this piece has a voice in it
        var lastText = ""
        var lastTextAt = 0L
        var lastVoiceAt = begin
        var secFrames = 0; var secMaxDb = -120.0; var secMaxP = 0f

        /** Close the current piece: its words are worked out while we go on listening. */
        suspend fun cut() {
            val local = stt.finish()
            val audio = pcm
            pcm = ArrayList()
            if (!voiced && local.isBlank()) return // the pause after the last piece
            if (local.isNotBlank()) before.append(' ').append(local)
            pieces += scope.async {
                val t0 = System.nanoTime()
                (if (remote) transcribeRemote(audio, local, t0) else null) ?: Heard(local, 0).takeIf { local.isNotBlank() }
            }
        }
        suspend fun done(reason: String): Heard? {
            val t0 = System.nanoTime()
            cut()
            val heard = pieces.mapNotNull { it.await() }
            val text = heard.joinToString(" ") { it.text.trim() }
            Log.i(TAG, "end of speech ($reason) after ${System.currentTimeMillis() - begin} ms, ${pieces.size} piece(s), voice ×%.1f: \"$text\"".format(voice.gain))
            val main = heard.maxByOrNull { it.text.length } ?: return null // the longest piece knows the language best
            return Heard(text, (System.nanoTime() - t0) / 1_000_000, main.lang, main.langProb, main.short && heard.size == 1)
        }
        try {
            while (true) {
                val now = System.currentTimeMillis()
                val text = stt.partial.value
                if (text != lastText) {
                    if (lastText.isEmpty() && !endpointer.inSpeech && !vadStarted) voice.wasSpeech()
                    lastText = text; lastTextAt = now
                }
                val started = vadStarted || text.isNotBlank() || pieces.isNotEmpty()
                if (started && !vadStarted) (_state.value as? SessionState.Listening)?.takeIf { !it.hearing }?.let { _state.value = it.copy(hearing = true) }
                // Recognizer-driven end: text stable and the VAD hears nothing.
                val settled = if (endpointer.long || pieces.isNotEmpty() || text.count { it == ' ' } >= LONG_WORDS) STABLE_TEXT_LONG_MS else STABLE_TEXT_MS
                if ((text.isNotBlank() || pieces.isNotEmpty()) && !endpointer.inSpeech && now - maxOf(lastTextAt, pieceAt) > settled) return done("stable text")
                if (!started && now > deadline) return null
                // A barge-in onset (or VAD blip) that never became words: don't hold the mic.
                if (started && pieces.isEmpty() && text.isBlank() && !endpointer.inSpeech && now > deadline && now - lastVoiceAt > STABLE_TEXT_MS) {
                    Log.i(TAG, "no words after ${now - begin} ms: nothing said")
                    return null
                }
                if (now - begin > MAX_LISTEN_MS) return if (started) done("max length") else null

                val frame = withTimeoutOrNull(200) { capture.frames.receive() } ?: continue
                stt.write(frame)
                if (remote) pcm.add(frame)
                dump.push(frame)
                meter(frame)
                val p = detect(frame)
                if (p >= endpointer.startAt) { lastVoiceAt = System.currentTimeMillis(); voiced = true }
                secMaxP = maxOf(secMaxP, p); secMaxDb = maxOf(secMaxDb, dbfs(frame))
                if (++secFrames == 25) {
                    Log.d(TAG, "listen: max %.1f dBFS, max speech prob %.2f, voice ×%.1f, vad=$vadStarted, text=\"$text\"".format(secMaxDb, secMaxP, voice.gain))
                    secFrames = 0; secMaxDb = -120.0; secMaxP = 0f
                }
                when (endpointer.push(p)) {
                    Endpointer.Event.SPEECH_START -> {
                        vadStarted = true
                        (_state.value as? SessionState.Listening)?.let { _state.value = it.copy(hearing = true) }
                    }
                    Endpointer.Event.SPEECH_END -> {
                        // A pause mid-sentence: only end if the recognizer agrees nothing new is coming.
                        // With remote recognition the phone's recognizer may not know the language: trust the VAD.
                        if (stt.partial.value.isNotBlank() || pieces.isNotEmpty() || remote) return done("vad end")
                    }
                    Endpointer.Event.NONE -> {}
                }
                // Still talking: go on in pieces. The recognizer closing early only matters while there is a voice to hear.
                val age = now - pieceAt
                val dip = p < endpointer.stayAt
                val full = age > PIECE_MS && (dip || age > PIECE_MS + PIECE_GRACE_MS)
                if (started && (full || stt.closed && endpointer.inSpeech && age > PIECE_MIN_MS && text.isNotBlank())) {
                    Log.i(TAG, "still talking after ${now - begin} ms: next piece (${if (full) "length" else "recognizer closed"})")
                    cut()
                    stt.begin(lang)
                    pieceAt = System.currentTimeMillis()
                    lastText = ""
                    voiced = false
                }
            }
        } finally {
            partialJob.cancel()
            pieces.forEach { it.cancel() }
        }
    }

    /**
     * The server's transcript of [frames] (with the language it heard), or null to keep the phone's
     * [local] text. In auto mode the server picks among the enabled languages; without a reported
     * language the text itself is guessed.
     */
    private suspend fun transcribeRemote(frames: List<ShortArray>, local: String, t0: Long): Heard? {
        val samples = frames.sumOf { it.size }
        if (samples < MIN_REMOTE_ASR_SAMPLES) return null
        val pcm = ShortArray(samples).also { out -> var i = 0; for (f in frames) { f.copyInto(out, i); i += f.size } }
        val (forced, candidates) = pawnApp.language.tracker.asrPlan()
        val r = brain.edge.transcribe(pcm, forced, candidates) ?: return null
        if (r.text.isBlank()) return null
        val heardLang = Lang.ofOrNull(r.language)
        // Parakeet does no language ID: with several candidates the server returns none and the
        // words are the only evidence, which is weak (stop words), so switching needs the stricter
        // threshold, as for short clips.
        val guessed = forced == null && heardLang == null
        val (lang, prob) = when {
            forced != null -> forced to 1.0
            heardLang != null -> heardLang to (r.languageProb ?: 1.0)
            else -> Languages.guessFromText(r.text, candidates.map { it.code })
                .let { (c, p) -> Lang.ofOrNull(c) to p }
        }
        Log.i(TAG, "remote asr (${r.model}, ${r.ms?.toInt()} ms): \"${r.text}\" [${lang?.code} %.2f${if (guessed) " from words" else ""}] local was \"$local\"".format(prob))
        return Heard(r.text, (System.nanoTime() - t0) / 1_000_000, lang, prob, short = guessed || samples < SHORT_CLIP_SAMPLES)
    }

    private class Spoken(val text: String, val bargeIn: List<ShortArray>?)

    /** Speak the reply; returns the frames that interrupted it if the user barged in. */
    private suspend fun speak(turn: Turn, lang: Lang, plan: RoutePlan): Spoken {
        val echoFree = plan.echoFree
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
        // On headphones our voice never reaches the mic: react faster, no convergence time needed.
        val needFrames = if (echoFree) BARGE_IN_FRAMES_HEADSET else BARGE_IN_FRAMES
        val settle = if (echoFree) 1 else 5
        tapped = false
        try {
            while (true) {
                if (queued && (lastUtterance?.isCompleted != false)) break
                if (tapped) {
                    tapped = false
                    producer.cancel()
                    tts.stop()
                    Log.i(TAG, "button interrupt after ${frames * 40} ms")
                    _cues.tryEmit(CoreCue.BARGE)
                    if (plan.hearsItself) discardTail(TAIL_AFTER_STOP_MS)
                    return Spoken(text.toString().trim(), listOf(ShortArray(MicCapture.FRAME)))
                }
                val frame = withTimeoutOrNull(100) { capture.frames.receive() } ?: continue
                frames++
                meter(frame)
                // Nothing removes our voice from this mic: whatever the VAD hears is most likely Pawn.
                if (plan.hearsItself) continue
                recent.addLast(frame); if (recent.size > PREROLL_FRAMES) recent.removeFirst()
                // AEC removes our voice, so sustained speech here is the user. Ignore the first 200 ms
                // while the canceller converges on the new playback.
                run = if (vad.prob(frame) >= 0.5f && frames > settle) run + 1 else 0
                if (run >= needFrames) {
                    producer.cancel()
                    tts.stop()
                    Log.i(TAG, "barge-in after ${frames * 40} ms")
                    _cues.tryEmit(CoreCue.BARGE)
                    return Spoken(text.toString().trim(), recent.toList())
                }
            }
        } finally {
            producer.cancel() // finished already, unless a call cancelled this reply
        }
        // The last words are still in the Bluetooth buffer (and the room) when TTS reports done.
        if (plan.hearsItself) discardTail(TAIL_AFTER_REPLY_MS)
        return Spoken(text.toString().trim(), null)
    }

    /** Throw away the mic for [ms]: the playback tail that would otherwise be heard as the user. */
    private suspend fun discardTail(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            withTimeoutOrNull(100) { capture.frames.receive() }
        }
        drain()
    }

    private val dump = SessionDump(app) { pawnApp.sessionPrefs.dump.value }
    private fun dbfs(f: ShortArray): Double {
        var sum = 0.0
        for (v in f) { val x = v / 32768.0; sum += x * x }
        val rms = sqrt(sum / f.size)
        return if (rms < 1e-6) -120.0 else 20 * log10(rms)
    }

    private fun drain() { while (capture.frames.tryReceive().isSuccess) { /* discard */ } }

    fun shutdown() { stop(); tts.shutdown() }

    companion object {
        /** Under ~0.3 s of audio there is nothing worth sending to the server. */
        private const val MIN_REMOTE_ASR_SAMPLES = 16_000 * 3 / 10
        /** Clips under 2 s carry too little for a confident language switch. */
        private const val SHORT_CLIP_SAMPLES = 16_000 * 2
        private const val TAG = "PawnSession"
        const val FIRST_TURN_MS = 7000L
        const val FOLLOW_UP_MS = 4500L
        const val BARGE_IN_FRAMES = 4 // 160 ms of speech
        const val BARGE_IN_FRAMES_HEADSET = 3 // 120 ms
        /** Bluetooth (A2DP) output lags 150-300 ms behind TTS, plus the room's reverb on a speakerphone. */
        const val TAIL_AFTER_REPLY_MS = 600L
        const val TAIL_AFTER_STOP_MS = 400L
        /** Conversation style: how long after a reply to wait for the user to talk back before ending. */
        const val CONVERSATION_FOLLOW_UP_MS = 8000L
        private val HUSH = setOf("stop", "basta", "zitto", "zitta", "silenzio", "fermati", "aspetta", "shh", "wait", "quiet", "enough")
        const val PREROLL_FRAMES = 15 // 600 ms
        const val THINKING_CUE_MS = 700L
        const val STABLE_TEXT_MS = 1100L
        const val STABLE_TEXT_LONG_MS = 1900L
        const val LONG_WORDS = 12
        /** A long utterance is transcribed in pieces of about this; a cut waits up to the grace for the voice to dip. */
        const val PIECE_MS = 30_000L
        const val PIECE_GRACE_MS = 3000L
        const val PIECE_MIN_MS = 2000L
        const val MAX_LISTEN_MS = 300_000L
        const val CALL_PAUSE_MAX_MS = 60 * 60_000L
        const val RESUME_SETTLE_MS = 800L
        const val RESUME_CUE_MAX_MS = 6000L
    }
}

/** dBFS → 0..1 for the presence core: −60 dBFS is silence, −10 is loud; quantized so jitter doesn't redraw. */
internal fun coreLevel(db: Double): Float {
    val v = ((db + 60) / 50).coerceIn(0.0, 1.0)
    return (round(v * 50) / 50).toFloat()
}
