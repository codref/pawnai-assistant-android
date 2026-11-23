package com.pawnai.assistant.spike

import android.content.Context
import com.pawnai.assistant.speech.wake.WakeWordDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Correctness check for the Kotlin port: score WAVs pushed to files/wake_test/ and compare with
 * the Python openwakeword reference (max score per file, plus a per-chunk trace of the first file).
 */
class WakeFileProbe(private val context: Context) {
    suspend fun run() = withContext(Dispatchers.Default) {
        SpikeLog.i("== Wake file probe ==")
        val dir = context.getExternalFilesDir("wake_test")!!
        val files = dir.listFiles { f -> f.name.endsWith(".wav") }.orEmpty().sortedBy { it.name }
        if (files.isEmpty()) { SpikeLog.i("no WAVs in ${dir.absolutePath}"); return@withContext }
        for (backend in WakeWordDetector.Backend.entries) {
        SpikeLog.i("-- backend $backend")
        val det = WakeWordDetector(context, backend = backend)
        var traced = false
        var nanos = 0L; var chunks = 0L; val stages = LongArray(3)
        for (f in files) {
            det.reset()
            val pcm = Pcm.readWavAs16kMono(f) + ShortArray(16000)
            val scores = mutableListOf<Float>()
            var i = 0
            while (i + WakeWordDetector.CHUNK <= pcm.size) {
                det.accept(pcm.copyOfRange(i, i + WakeWordDetector.CHUNK))?.let { scores += it }
                i += WakeWordDetector.CHUNK
            }
            nanos += det.totalNanos; chunks += det.chunks; for (k in 0..2) stages[k] += det.stageNanos[k]
            if (backend == WakeWordDetector.Backend.XNNPACK) SpikeLog.i("%s %.4f".format(f.name, scores.maxOrNull() ?: 0f))
            if (!traced && f.name.startsWith("pos_")) {
                SpikeLog.i("trace " + scores.joinToString(" ") { "%.3f".format(it) })
                traced = true
            }
        }
        SpikeLog.i("$backend inference: %.2f ms per 80 ms chunk (%d chunks)".format(nanos / 1e6 / chunks, chunks) +
            " — mel %.2f, embedding %.2f, classifier %.2f ms".format(stages[0] / 1e6 / chunks, stages[1] / 1e6 / chunks, stages[2] / 1e6 / chunks))
        det.close()
        }
    }
}
