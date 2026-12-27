package com.pawnai.assistant.speech.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.pawnai.assistant.bridge.WakeModels
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.EnumSet
import kotlin.random.Random

/**
 * openWakeWord streaming pipeline on onnxruntime-android, matching openwakeword/utils.py:
 * every 80 ms (1280 samples @16 kHz) → melspectrogram over the last 1760 samples (x/10 + 2)
 * → embedding over the last 76 mel frames → wake classifier over the last 16 embeddings.
 * Single-threaded on purpose: it runs all day, so efficiency beats latency.
 */
class WakeWordDetector(
    private val context: Context,
    wakeAsset: String = DEFAULT_WAKE,
    val backend: Backend = Backend.XNNPACK,
) : Closeable {
    enum class Backend { CPU, XNNPACK, NNAPI }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        if (backend == Backend.XNNPACK) addXnnpack(mapOf("intra_op_num_threads" to "1"))
    }
    /** NNAPI (MediaTek APU) only for the embedding model, the expensive stage with static shapes. */
    private val embOpts = if (backend != Backend.NNAPI) opts else OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        addNnapi(EnumSet.of(ai.onnxruntime.providers.NNAPIFlags.USE_FP16))
    }
    private fun load(asset: String, o: OrtSession.SessionOptions = opts) =
        env.createSession(context.assets.open(asset).use { it.readBytes() }, o)
    private val mel = load("wake/melspectrogram.onnx")
    private val emb = load("wake/embedding_model.onnx", embOpts)
    /** The model pawn-server serves (Settings → Phone bridge → wake model) wins over the bundled one. */
    private val wake = WakeModels.current(context)
        ?.takeIf { wakeAsset == DEFAULT_WAKE }
        ?.let { f -> runCatching { env.createSession(f.readBytes(), opts) }.getOrNull() }
        ?: load(wakeAsset)
    private val melIn = mel.inputNames.first()
    private val embIn = emb.inputNames.first()
    private val wakeIn = wake.inputNames.first()

    private val window = FloatArray(CHUNK + CONTEXT)
    private val pending = ShortArray(CHUNK)
    private var pendingN = 0
    private val melFrames = ArrayDeque<FloatArray>()
    private val features = ArrayDeque<FloatArray>()

    /** Mean inference time per 80 ms chunk, for the battery/CPU probe. */
    var totalNanos = 0L; private set
    var chunks = 0L; private set
    /** Per-stage totals (mel, embedding, classifier) in ns. */
    val stageNanos = LongArray(3)

    init { reset() }

    fun reset() {
        window.fill(0f); pendingN = 0
        melFrames.clear(); features.clear()
        // Same warm-up as openwakeword: embeddings of 4 s of low-level noise, mel buffer of ones.
        val rnd = Random(0)
        val noise = ShortArray(CHUNK) 
        repeat(16000 * 4 / CHUNK) {
            for (i in noise.indices) noise[i] = rnd.nextInt(-1000, 1000).toShort()
            processChunk(noise)
        }
        melFrames.clear()
        repeat(MEL_WINDOW) { melFrames.addLast(FloatArray(MEL_BINS) { 1f }) }
        window.fill(0f)
        totalNanos = 0; chunks = 0; stageNanos.fill(0)
    }

    /** Feed audio; returns the score of the last complete 80 ms chunk, or null if none completed. */
    fun accept(samples: ShortArray, n: Int = samples.size): Float? {
        var score: Float? = null
        var i = 0
        while (i < n) {
            val take = minOf(CHUNK - pendingN, n - i)
            System.arraycopy(samples, i, pending, pendingN, take)
            pendingN += take; i += take
            if (pendingN == CHUNK) { score = processChunk(pending); pendingN = 0 }
        }
        return score
    }

    private fun processChunk(chunk: ShortArray): Float {
        val t0 = System.nanoTime()
        // slide: keep the last CONTEXT samples, append the new chunk (as int16-valued floats)
        System.arraycopy(window, CHUNK, window, 0, CONTEXT)
        for (k in 0 until CHUNK) window[CONTEXT + k] = chunk[k].toFloat()

        val tMel = System.nanoTime()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(1, window.size.toLong())).use { x ->
            mel.run(mapOf(melIn to x)).use { out ->
                val fb = (out[0] as OnnxTensor).floatBuffer
                val frames = fb.remaining() / MEL_BINS
                repeat(frames) {
                    val f = FloatArray(MEL_BINS) { fb.get() / 10f + 2f }
                    melFrames.addLast(f)
                }
            }
        }
        while (melFrames.size > MEL_WINDOW) melFrames.removeFirst()
        val tEmb = System.nanoTime()
        stageNanos[0] += tEmb - tMel

        var score = 0f
        if (melFrames.size == MEL_WINDOW) {
            val buf = FloatBuffer.allocate(MEL_WINDOW * MEL_BINS)
            melFrames.forEach { buf.put(it) }
            buf.flip()
            OnnxTensor.createTensor(env, buf, longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1)).use { x ->
                emb.run(mapOf(embIn to x)).use { out ->
                    val fb = (out[0] as OnnxTensor).floatBuffer
                    features.addLast(FloatArray(EMB) { fb.get() })
                }
            }
            while (features.size > FEATURES) features.removeFirst()
            val tWake = System.nanoTime()
            stageNanos[1] += tWake - tEmb
            if (features.size == FEATURES) {
                val fbuf = FloatBuffer.allocate(FEATURES * EMB)
                features.forEach { fbuf.put(it) }
                fbuf.flip()
                OnnxTensor.createTensor(env, fbuf, longArrayOf(1, FEATURES.toLong(), EMB.toLong())).use { x ->
                    wake.run(mapOf(wakeIn to x)).use { out -> score = (out[0] as OnnxTensor).floatBuffer.get() }
                }
                stageNanos[2] += System.nanoTime() - tWake
            }
        }
        totalNanos += System.nanoTime() - t0
        chunks++
        return score
    }

    override fun close() {
        mel.close(); emb.close(); wake.close(); opts.close(); if (embOpts !== opts) embOpts.close()
    }

    companion object {
        const val DEFAULT_WAKE = "wake/hey_pawn.onnx"
        const val CHUNK = 1280
        const val CONTEXT = 480 // 160 * 3
        const val MEL_BINS = 32
        const val MEL_WINDOW = 76
        const val EMB = 96
        const val FEATURES = 16
    }
}
