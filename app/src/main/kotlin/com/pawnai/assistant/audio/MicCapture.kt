package com.pawnai.assistant.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The single owner of the microphone: one AudioRecord at 16 kHz mono PCM16, in [MicCapture.FRAME]-sample
 * frames (40 ms, the Silero VAD frame), fanned out to every open [MicCapture] (the voice session, the
 * recorder, the audio tester).
 *
 * The highest-priority tap decides the source, route and effects: the session's echo-cancelled
 * headset mic while it runs, the plain phone mic for a recording on its own. When that changes the
 * capture restarts (a gap of a few frames). Each tap applies its own gain.
 */
object MicHub {
    private const val TAG = "PawnMic"
    private val taps = CopyOnWriteArrayList<MicCapture>()
    private var worker: Thread? = null
    @Volatile private var running = false
    private var config: Config? = null

    private data class Config(val source: Int, val device: AudioDeviceInfo?, val effects: Boolean)

    /** The input device the platform actually routed the capture to (null when idle). */
    @Volatile var routed: AudioDeviceInfo? = null
        private set
    /** Which platform effects (echo canceller, noise suppressor) are running. */
    @Volatile var effectsInfo: String = ""
        private set

    @Synchronized internal fun open(tap: MicCapture) {
        if (tap !in taps) taps += tap
        reconfigure()
    }

    @Synchronized internal fun close(tap: MicCapture) {
        taps -= tap
        reconfigure()
    }

    private fun reconfigure() {
        val lead = taps.maxByOrNull { it.priority }
        val want = lead?.let { Config(it.source, it.device, it.effects) }
        if (want == config && running) return
        stopWorker()
        config = want
        if (want != null) startWorker(want)
    }

    @SuppressLint("MissingPermission")
    private fun startWorker(c: Config) {
        running = true
        worker = thread(name = "pawn-mic", priority = Thread.MAX_PRIORITY) {
            val minBuf = AudioRecord.getMinBufferSize(MicCapture.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(c.source, MicCapture.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, MicCapture.FRAME * 2 * 8))
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord: ${e.message}"); running = false; return@thread
            }
            c.device?.let { rec.setPreferredDevice(it) }
            val aec = if (c.effects && c.source == MediaRecorder.AudioSource.VOICE_COMMUNICATION && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
            val ns = if (c.effects && NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
            effectsInfo = listOfNotNull(aec?.let { "AEC" }, ns?.let { "NS" }).joinToString("+").ifEmpty { "none" }
            try {
                rec.startRecording()
                routed = rec.routedDevice
                while (running) {
                    val buf = ShortArray(MicCapture.FRAME)
                    var n = 0
                    while (n < MicCapture.FRAME && running) {
                        val r = rec.read(buf, n, MicCapture.FRAME - n)
                        if (r <= 0) break
                        n += r
                    }
                    if (n != MicCapture.FRAME) continue
                    val last = taps.size - 1
                    taps.forEachIndexed { i, tap -> tap.deliver(if (i == last) buf else buf.copyOf()) }
                }
            } finally {
                runCatching { rec.stop() }
                rec.release(); aec?.release(); ns?.release()
                routed = null
            }
        }
    }

    private fun stopWorker() {
        running = false
        worker?.let { if (it !== Thread.currentThread()) it.join(500) }
        worker = null
    }
}

/**
 * A tap on [MicHub]: frames on [frames] while started. If the consumer falls behind, the oldest frames
 * are dropped. [priority]: who decides the capture when several taps are open (see [MicHub]).
 */
class MicCapture(
    internal val priority: Int = SESSION,
    internal var source: Int = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
    capacity: Int = 50,
) : Closeable {
    internal var device: AudioDeviceInfo? = null
    internal var effects = true
    private val channel = Channel<ShortArray>(capacity = capacity, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val frames: ReceiveChannel<ShortArray> get() = channel
    @Volatile private var open = false

    /** The input device the platform actually routed the capture to (null until recording starts). */
    val routed: AudioDeviceInfo? get() = if (open) MicHub.routed else null
    /** Which platform effects (echo canceller, noise suppressor) are running on the capture. */
    val effectsInfo: String get() = MicHub.effectsInfo

    /**
     * Digital input gain in dB, applied to this tap's frames before anyone sees them (VAD, STT, wake).
     * Some Bluetooth headsets deliver their call mic far too quietly; this lifts it. Can change live.
     */
    @Volatile var gainDb: Float = 0f

    /**
     * Start on [source], pinned to [device] when given (a headset mic, or the phone's own).
     * [effects] = false skips the platform echo canceller / noise suppressor (diagnostics only).
     */
    fun start(source: Int, device: AudioDeviceInfo?, effects: Boolean = true) {
        this.source = source
        this.device = device
        this.effects = effects
        open = false // a new config: re-open so the hub reconsiders it
        start()
    }

    fun start() {
        if (open) return
        open = true
        MicHub.open(this)
    }

    fun stop() {
        if (!open) return
        open = false
        MicHub.close(this)
        while (channel.tryReceive().isSuccess) { /* drain */ }
    }

    override fun close() = stop()

    internal fun deliver(frame: ShortArray) {
        if (open) channel.trySend(applyGain(frame, gainDb))
    }

    companion object {
        /** Tap priorities: the higher one decides source and route. */
        const val RECORDER = 0
        const val SESSION = 10
        const val DIAGNOSTICS = 20

        /** Scale by [db] with a soft knee above ~-3 dBFS, so loud syllables bend instead of hard-clipping. */
        fun applyGain(buf: ShortArray, db: Float): ShortArray {
            if (db <= 0.01f) return buf
            val g = Math.pow(10.0, db / 20.0)
            val knee = 0.7 * 32767
            val room = 32767 - knee
            for (i in buf.indices) {
                val x = buf[i] * g
                val a = kotlin.math.abs(x)
                val y = if (a <= knee) a else knee + room * kotlin.math.tanh((a - knee) / room)
                buf[i] = (if (x < 0) -y else y).toInt().toShort()
            }
            return buf
        }

        const val RATE = 16000
        const val FRAME = 640
    }
}
