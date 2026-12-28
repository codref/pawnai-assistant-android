package com.pawnai.assistant.speech.vad

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Silero VAD (h/c-state ONNX, as bundled with openWakeWord), 16 kHz, 640-sample frames. */
class SileroVad(context: Context) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
    private val session = env.createSession(context.assets.open("wake/silero_vad.onnx").use { it.readBytes() }, opts)
    private var h = FloatArray(2 * 64)
    private var c = FloatArray(2 * 64)
    private val frame = FloatArray(FRAME)
    private val sr = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000)), longArrayOf())

    var nanos = 0L; private set

    fun reset() { h.fill(0f); c.fill(0f) }

    /** Speech probability of the loudest-scoring 640-sample frame in [samples], heard with [gain] (see [VoiceLevel]). */
    fun prob(samples: ShortArray, n: Int = samples.size, gain: Float = 1f): Float {
        val t0 = System.nanoTime()
        var best = 0f
        var off = 0
        while (off + FRAME <= n) {
            for (i in 0 until FRAME) frame[i] = (samples[off + i] * gain / 32767f).coerceIn(-1f, 1f)
            OnnxTensor.createTensor(env, FloatBuffer.wrap(frame), longArrayOf(1, FRAME.toLong())).use { x ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(2, 1, 64)).use { ht ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(2, 1, 64)).use { ct ->
                        session.run(mapOf("input" to x, "sr" to sr, "h" to ht, "c" to ct)).use { out ->
                            best = maxOf(best, (out[0] as OnnxTensor).floatBuffer.get())
                            h = FloatArray(128).also { (out[1] as OnnxTensor).floatBuffer.get(it) }
                            c = FloatArray(128).also { (out[2] as OnnxTensor).floatBuffer.get(it) }
                        }
                    }
                }
            }
            off += FRAME
        }
        nanos += System.nanoTime() - t0
        return best
    }

    override fun close() { sr.close(); session.close(); opts.close() }

    companion object { const val FRAME = 640 }
}
