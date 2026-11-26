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

    /** Start on [source], pinned to [device] when given (a headset mic, or the phone's own). */
    fun start(source: Int, device: android.media.AudioDeviceInfo?) {
        this.source = source
        preferred = device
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
            val aec = if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
            val ns = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
            try {
                rec.startRecording()
                while (running) {
                    val buf = ShortArray(FRAME)
                    var n = 0
                    while (n < FRAME && running) {
                        val r = rec.read(buf, n, FRAME - n)
                        if (r <= 0) break
                        n += r
                    }
                    if (n == FRAME) channel.trySend(buf)
                }
            } finally {
                runCatching { rec.stop() }
                rec.release(); aec?.release(); ns?.release()
            }
        }
    }

    fun stop() {
        running = false
        worker?.join(500)
        worker = null
        while (channel.tryReceive().isSuccess) { /* drain */ }
    }

    override fun close() = stop()

    companion object {
        const val RATE = 16000
        const val FRAME = 640
    }
}
