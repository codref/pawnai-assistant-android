package com.pawnai.assistant.audio

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.speech.stt.StreamingStt
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Which route the audio test captures on. */
enum class TestRoute(val label: String) {
    SESSION("As session"),
    PHONE_MIC("Phone mic"),
    HEADSET_MIC("Headset mic"),
}

/** Capture source override; [ROUTE] = whatever the route plan picks (what a session uses). */
enum class TestSource(val label: String, val value: Int) {
    ROUTE("Route default", -1),
    VOICE_COMMUNICATION("VOICE_COMM", MediaRecorder.AudioSource.VOICE_COMMUNICATION),
    VOICE_RECOGNITION("VOICE_RECOG", MediaRecorder.AudioSource.VOICE_RECOGNITION),
    MIC("MIC", MediaRecorder.AudioSource.MIC),
    UNPROCESSED("UNPROCESSED", MediaRecorder.AudioSource.UNPROCESSED),
}

data class AudioTestState(
    val phase: Phase = Phase.IDLE,
    val route: String = "",
    /** The input device the capture actually landed on. */
    val input: String = "",
    val inputIsHeadset: Boolean = false,
    /** Where Pawn's voice (and the playback) goes. */
    val output: String = "",
    val outputIsHeadset: Boolean = false,
    val source: String = "",
    val effects: String = "",
    /** Time for the call link (SCO / LE Audio) to come up, -1 = not a call route. */
    val linkMs: Long = -1,
    val rmsDb: Float = -90f,
    val peakDb: Float = -90f,
    val peakHoldDb: Float = -90f,
    /** Recent frame RMS levels (dBFS), oldest first, for the level history strip. */
    val history: List<Float> = emptyList(),
    val noiseFloorDb: Float = -90f,
    val speechDb: Float = -90f,
    /** Energy 4–7.8 kHz relative to 300–3400 Hz on speech frames; null = no speech yet. */
    val highBandDb: Float? = null,
    val clipped: Int = 0,
    val dropouts: Int = 0,
    val silentStart: Boolean = false,
    val durationMs: Long = 0,
    val partial: String = "",
    val transcript: String? = null,
    val sttMs: Long = -1,
    val hints: List<String> = emptyList(),
    /** The capture is the headset's own mic, so the headset gain applies. */
    val headsetMic: Boolean = false,
    val gainDb: Float = 0f,
    /** Headset mic gain that would bring your voice to a healthy level; null = keep the current one. */
    val suggestedGainDb: Float? = null,
    val wavPath: String? = null,
    val error: String? = null,
) {
    enum class Phase { IDLE, STARTING, RECORDING, TRANSCRIBING, PLAYING }
    val busy get() = phase != Phase.IDLE
}

/**
 * Diagnostics: record through the same route / capture / recognizer a session uses and show what
 * Pawn actually hears — devices, levels, noise floor, audio bandwidth (narrowband SCO call audio is
 * a common cause of bad Bluetooth transcription), and the transcript — then play it back.
 */
class AudioTester(private val app: AppContainer, private val scope: CoroutineScope) {
    private val am = app.getSystemService(AudioManager::class.java)
    private val routes get() = app.audioRoutes
    private val _state = MutableStateFlow(AudioTestState())
    val state: StateFlow<AudioTestState> = _state.asStateFlow()
    private var job: Job? = null
    @Volatile private var stopRequested = false
    private var lastPcm: ShortArray? = null
    private var lastPlan: RoutePlan? = null

    fun hasRecording() = lastPcm != null

    fun record(route: TestRoute, source: TestSource, effects: Boolean, lang: Lang, maxMs: Long = 15_000) {
        if (job?.isActive == true) return
        if (app.session.state.value != SessionState.Idle) {
            _state.value = AudioTestState(error = "A session is running: end it first.")
            return
        }
        stopRequested = false
        job = scope.launch(Dispatchers.Default) { runRecord(route, source, effects, lang, maxMs) }
    }

    fun stop() { stopRequested = true }

    fun play() {
        val pcm = lastPcm ?: return
        if (job?.isActive == true) return
        stopRequested = false
        job = scope.launch(Dispatchers.IO) { runPlay(pcm) }
    }

    private fun plan(route: TestRoute): RoutePlan {
        val h = routes.headset.value
        return when (route) {
            TestRoute.SESSION -> routes.plan(app.sessionPrefs.btPhoneMic.value)
            TestRoute.PHONE_MIC -> RoutePlan(
                "phone mic · normal mode", h, AudioManager.MODE_NORMAL, emptyList(), AudioRoutes.ASSISTANT,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC), h != null,
            )
            TestRoute.HEADSET_MIC -> routes.plan(btPhoneMic = false)
        }
    }

    private suspend fun runRecord(route: TestRoute, source: TestSource, effects: Boolean, lang: Lang, maxMs: Long) {
        val plan = plan(route)
        val src = if (source == TestSource.ROUTE) plan.captureSource else source.value
        val capture = MicCapture(MicCapture.DIAGNOSTICS)
        val stt = StreamingStt(app)
        val pcm = ArrayList<ShortArray>()
        val frameDbs = ArrayList<Float>()
        val history = ArrayDeque<Float>()
        var peakHold = -90f
        var peakHoldAt = 0L
        var clipped = 0
        var dropouts = 0
        var inZeroRun = false
        var heardSignal = false
        var leadingZeroFrames = 0
        var lo = 0.0
        var hi = 0.0
        _state.value = AudioTestState(
            phase = AudioTestState.Phase.STARTING, route = plan.label, source = sourceName(src),
            headsetMic = plan.headsetMic, gainDb = app.sessionPrefs.gainFor(plan),
        )
        busy.value = true
        // The wake service holds the mic in hands-free mode: give it a moment to let go.
        delay(150)
        try {
            routes.enter(plan) { change -> if (change != AudioRoutes.FocusChange.BACK) stopRequested = true }
            var linkMs = -1L
            if (plan.audioMode == AudioManager.MODE_IN_COMMUNICATION) {
                val t0 = System.currentTimeMillis()
                withTimeoutOrNull(4000) {
                    while (am.communicationDevice?.type !in plan.commDeviceTypes) delay(50)
                }
                linkMs = System.currentTimeMillis() - t0
                if (am.communicationDevice?.type !in plan.commDeviceTypes) linkMs = -2
            }
            val sttOk = stt.available
            if (sttOk) stt.begin(lang)
            val partials = if (sttOk) scope.launch { stt.partial.collect { p -> _state.update { it.copy(partial = p) } } } else null
            // Same boost a session would apply; follows the slider live.
            val gains = scope.launch {
                app.sessionPrefs.headsetMicGainDb.collect {
                    val g = app.sessionPrefs.gainFor(plan)
                    capture.gainDb = g
                    _state.update { s -> s.copy(gainDb = g) }
                }
            }
            capture.gainDb = app.sessionPrefs.gainFor(plan)
            capture.start(src, routes.mic(plan), effects)
            val started = System.currentTimeMillis()
            var lastUi = 0L
            while (!stopRequested && System.currentTimeMillis() - started < maxMs) {
                if (app.session.state.value != SessionState.Idle) break
                val frame = withTimeoutOrNull(1000) { capture.frames.receive() } ?: continue
                pcm += frame
                if (sttOk) stt.write(frame)
                var peak = 0
                var sum = 0.0
                for (s in frame) {
                    val a = abs(s.toInt()); if (a > peak) peak = a
                    if (a >= 32700) clipped++
                    sum += s.toDouble() * s
                }
                val zero = peak == 0
                if (!zero) heardSignal = true
                if (zero && !heardSignal) leadingZeroFrames++
                if (zero && heardSignal && !inZeroRun) dropouts++
                inZeroRun = zero
                val rms = db(sqrt(sum / frame.size) / 32768.0)
                val pk = db(peak / 32768.0)
                frameDbs += rms
                history.addLast(rms); if (history.size > HISTORY) history.removeFirst()
                val now = System.currentTimeMillis()
                if (pk >= peakHold || now - peakHoldAt > 1200) { peakHold = pk; peakHoldAt = now }
                val floor = percentile(frameDbs, 0.10f)
                // Bandwidth on frames clearly above the noise floor (speech).
                if (rms > max(floor + 12f, -50f)) {
                    val (l, h) = bands(frame)
                    lo += l; hi += h
                }
                if (now - lastUi > 60) {
                    lastUi = now
                    val routed = capture.routed
                    val out = outputDevice(plan)
                    _state.update {
                        it.copy(
                            phase = AudioTestState.Phase.RECORDING,
                            input = describe(routed), inputIsHeadset = isHeadset(routed),
                            output = describe(out), outputIsHeadset = isHeadset(out),
                            effects = capture.effectsInfo, linkMs = linkMs,
                            rmsDb = rms, peakDb = pk, peakHoldDb = peakHold, history = history.toList(),
                            noiseFloorDb = floor, speechDb = percentile(frameDbs, 0.95f),
                            highBandDb = if (lo > 0) db10(hi / lo) else null,
                            clipped = clipped, dropouts = dropouts, silentStart = leadingZeroFrames > 10,
                            durationMs = now - started,
                        )
                    }
                }
            }
            capture.stop()
            _state.update { it.copy(phase = AudioTestState.Phase.TRANSCRIBING, rmsDb = -90f, peakDb = -90f) }
            val t0 = System.currentTimeMillis()
            val text = if (sttOk) stt.finish(timeoutMs = 3000) else null
            val sttMs = System.currentTimeMillis() - t0
            partials?.cancel()
            gains.cancel()
            val all = concat(pcm)
            lastPcm = all
            lastPlan = plan
            val wav = File(app.filesDir, "audio_test.wav").also { writeWav(it, all) }
            _state.update {
                val s = it.copy(
                    phase = AudioTestState.Phase.IDLE,
                    transcript = text ?: "(no on-device recognizer available)",
                    sttMs = sttMs, wavPath = wav.absolutePath,
                    highBandDb = if (lo > 0) db10(hi / lo) else null,
                )
                val suggested = suggestGain(s).takeIf { plan.headsetMic && it != null && abs(it - s.gainDb) >= 3f }
                s.copy(hints = hints(s, plan, frameDbs.isEmpty()), suggestedGainDb = suggested)
            }
            Log.i(TAG, "audio test: ${_state.value}")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "audio test failed", e)
            _state.update { it.copy(phase = AudioTestState.Phase.IDLE, error = e.message ?: e.toString()) }
        } finally {
            withContext(NonCancellable) {
                capture.stop()
                runCatching { stt.cancel() }
                runCatching { routes.exit() }
                busy.value = false
                if (_state.value.busy) _state.update { it.copy(phase = AudioTestState.Phase.IDLE) }
            }
        }
    }

    /** Play the last recording on the media path (A2DP / speaker), so what you hear is what the recognizer got. */
    private suspend fun runPlay(pcm: ShortArray) {
        val attrs = AudioRoutes.ASSISTANT
        val out = am.getAudioDevicesForAttributes(attrs).firstOrNull()
        _state.update {
            it.copy(phase = AudioTestState.Phase.PLAYING, output = describe(out), outputIsHeadset = isHeadset(out))
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(MicCapture.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val ms = pcm.size * 1000L / MicCapture.RATE
            val t0 = System.currentTimeMillis()
            while (!stopRequested && System.currentTimeMillis() - t0 < ms + 100) delay(50)
        } finally {
            withContext(NonCancellable) {
                runCatching { track.stop() }
                track.release()
                _state.update { it.copy(phase = AudioTestState.Phase.IDLE) }
            }
        }
    }

    private fun outputDevice(plan: RoutePlan): AudioDeviceInfo? =
        if (plan.audioMode == AudioManager.MODE_IN_COMMUNICATION) am.communicationDevice
        else am.getAudioDevicesForAttributes(plan.playback).firstOrNull()

    private fun hints(s: AudioTestState, plan: RoutePlan, empty: Boolean): List<String> = buildList {
        if (empty) { add("No audio frames arrived at all: the mic could not be opened."); return@buildList }
        if (s.linkMs == -2L) add("The call link to the headset never came up: the platform kept another device. Try reconnecting the headset.")
        if (s.speechDb < -85f) add("Digital silence: the mic delivered only zeros. The route is not really connected (SCO not up?) or the mic is blocked by another app.")
        else {
            if (s.silentStart) add("The first ~0.5 s were pure silence: the Bluetooth link was still opening. Pawn may cut the start of what you say.")
            if (s.dropouts > 0) add("${s.dropouts} dropout(s): zero gaps in the middle of the audio — the Bluetooth link is losing packets (distance, interference, Wi-Fi 2.4 GHz).")
            if (s.speechDb < -40f) add(
                "Very quiet: your voice reaches only %.0f dBFS (healthy: around %.0f). The recognizer and the end-of-speech detector will miss words. ".format(s.speechDb, TARGET_DB) +
                    if (plan.headsetMic) "Raise the headset mic gain (suggested below), or try the VOICE_RECOG source / effects off — on some headsets the call path is attenuated."
                    else "Speak closer to the phone or try another source.",
            )
            if (s.clipped > 0) add("Clipping (${s.clipped} samples at full scale): too loud, distortion.")
            val snr = s.speechDb - s.noiseFloorDb
            if (snr < 15f) add("Noisy: speech is only %.0f dB above the background.".format(snr))
            s.highBandDb?.let { hb ->
                if (hb < NARROW_DB) add(
                    "Narrowband audio (nothing above ~4 kHz): this is 8 kHz Bluetooth call audio (SCO/CVSD, no wideband mSBC). " +
                        "Recognition degrades a lot — compare with \"Phone mic\", or enable \"phone mic\" for Bluetooth in Audio & session.",
                )
            }
        }
        if (s.transcript.isNullOrBlank()) add("The recognizer returned nothing.")
        if (isEmpty()) add("Looks healthy.")
        if (plan.audioMode == AudioManager.MODE_IN_COMMUNICATION && s.effects.contains("NS")) add("Tip: the noise suppressor runs on top of the headset's own; try with effects off to compare.")
    }

    companion object {
        private const val TAG = "PawnAudioTest"
        const val HISTORY = 125 // 5 s of 40 ms frames
        /** High band (4–7.8 kHz) vs speech band below this → narrowband. */
        const val NARROW_DB = -40f
        /** Where we want speech (p95 frame RMS) to sit after gain. */
        const val TARGET_DB = -22f

        /** Gain (3 dB steps) that would put the voice at [TARGET_DB]; null without enough voice. */
        fun suggestGain(s: AudioTestState): Float? {
            if (s.speechDb < -85f || s.speechDb - s.noiseFloorDb < 6f) return null
            val raw = s.speechDb - s.gainDb
            val g = (Math.round((TARGET_DB - raw) / 3f) * 3f).coerceIn(0f, SessionPrefs.MAX_GAIN_DB)
            return g
        }

        /** True while a test owns the mic: hands-free wake listening steps aside. */
        val busy = MutableStateFlow(false)

        fun db(x: Double): Float = if (x <= 1e-6) -120f else (20 * log10(x)).toFloat().coerceAtLeast(-120f)
        private fun db10(x: Double): Float = if (x <= 1e-12) -120f else (10 * log10(x)).toFloat()

        private fun percentile(v: List<Float>, p: Float): Float {
            if (v.isEmpty()) return -90f
            val s = v.sorted()
            return s[((s.size - 1) * p).toInt()]
        }

        fun sourceName(src: Int) = TestSource.entries.firstOrNull { it.value == src }?.label ?: "source $src"

        fun isHeadset(d: AudioDeviceInfo?) = d != null && d.type !in setOf(
            AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_TELEPHONY,
        )

        fun describe(d: AudioDeviceInfo?): String {
            if (d == null) return "—"
            val kind = when (d.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone mic"
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "phone speaker"
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO (call audio)"
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP (media)"
                AudioDeviceInfo.TYPE_BLE_HEADSET -> "LE Audio headset"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
                AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
                AudioDeviceInfo.TYPE_USB_DEVICE -> "USB device"
                AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
                else -> "device type ${d.type}"
            }
            val name = d.productName?.toString()?.takeIf { it.isNotBlank() && it != Build.MODEL }
            return listOfNotNull(kind, name).joinToString(" · ")
        }

        private fun concat(frames: List<ShortArray>): ShortArray {
            val out = ShortArray(frames.sumOf { it.size })
            var i = 0
            for (f in frames) { f.copyInto(out, i); i += f.size }
            return out
        }

        private fun writeWav(file: File, pcm: ShortArray) {
            val data = pcm.size * 2
            val bb = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("RIFF".toByteArray()); bb.putInt(36 + data); bb.put("WAVE".toByteArray())
            bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
            bb.putInt(MicCapture.RATE); bb.putInt(MicCapture.RATE * 2); bb.putShort(2); bb.putShort(16)
            bb.put("data".toByteArray()); bb.putInt(data)
            for (s in pcm) bb.putShort(s)
            file.writeBytes(bb.array())
        }

        private const val N = 512
        private val window = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }

        /** Energy in 300–3400 Hz and 4000–7800 Hz of one 16 kHz frame (Hann-windowed 512-point FFT). */
        fun bands(frame: ShortArray): Pair<Double, Double> {
            val re = DoubleArray(N) { if (it < frame.size) frame[it] / 32768.0 * window[it] else 0.0 }
            val im = DoubleArray(N)
            fft(re, im)
            val bin = MicCapture.RATE.toDouble() / N
            var lo = 0.0; var hi = 0.0
            for (k in 1 until N / 2) {
                val f = k * bin
                val p = re[k] * re[k] + im[k] * im[k]
                if (f in 300.0..3400.0) lo += p else if (f in 4000.0..7800.0) hi += p
            }
            return lo to hi
        }

        private fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang); val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                        val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                        re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                        re[i + k] += ar; im[i + k] += ai
                        val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
