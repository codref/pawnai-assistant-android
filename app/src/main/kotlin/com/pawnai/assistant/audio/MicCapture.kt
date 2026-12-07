package com.pawnai.assistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import java.io.Closeable
import kotlin.concurrent.thread

/**
 * The single owner of the microphone: 16 kHz mono PCM16 in [FRAME]-sample frames (40 ms, the
 * Silero VAD frame), delivered on [frames]. One consumer (the session) decides what each frame
 * feeds: VAD, STT, wake word. If the consumer falls behind, the oldest frames are dropped.
 */
class MicCapture(private var source: Int = MediaRecorder.AudioSource.VOICE_COMMUNICATION) : Closeable {
    private var preferred: android.media.AudioDeviceInfo? = null
    private val channel = Channel<ShortArray>(capacity = 50, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val frames: ReceiveChannel<ShortArray> get() = channel
    @Volatile private var running = false
    private var worker: Thread? = null
    private var effects = true
    /** The input device the platform actually routed the capture to (null until recording starts). */
    @Volatile var routed: android.media.AudioDeviceInfo? = null
        private set
    /** Which platform effects (echo canceller, noise suppressor) are running on the capture. */
    @Volatile var effectsInfo: String = ""
        private set
    /**
     * Digital input gain in dB, applied to every frame before anyone sees it (VAD, STT, wake).
     * Some Bluetooth headsets deliver their call mic far too quietly; this lifts it. Can change live.
     */
    @Volatile var gainDb: Float = 0f

    /**
     * Start on [source], pinned to [device] when given (a headset mic, or the phone's own).
     * [effects] = false skips the platform echo canceller / noise suppressor (diagnostics only).
     */
    fun start(source: Int, device: android.media.AudioDeviceInfo?, effects: Boolean = true) {
        this.source = source
        preferred = device
        this.effects = effects
        start()
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        worker = thread(name = "pawn-mic", priority = Thread.MAX_PRIORITY) {
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, FRAME * 2 * 8))
            preferred?.let { rec.setPreferredDevice(it) }
            val aec = if (effects && source == MediaRecorder.AudioSource.VOICE_COMMUNICATION && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
            val ns = if (effects && NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
            effectsInfo = listOfNotNull(aec?.let { "AEC" }, ns?.let { "NS" }).joinToString("+").ifEmpty { "none" }
            try {
                rec.startRecording()
                routed = rec.routedDevice
                while (running) {
                    val buf = ShortArray(FRAME)
                    var n = 0
                    while (n < FRAME && running) {
                        val r = rec.read(buf, n, FRAME - n)
                        if (r <= 0) break
                        n += r
                    }
                    if (n == FRAME) channel.trySend(applyGain(buf, gainDb))
                }
            } finally {
                runCatching { rec.stop() }
                rec.release(); aec?.release(); ns?.release()
            }
        }
    }

    fun stop() {
        running = false
        routed = null
        worker?.join(500)
        worker = null
        while (channel.tryReceive().isSuccess) { /* drain */ }
    }

    override fun close() = stop()

    companion object {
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
