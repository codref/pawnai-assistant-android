package com.pawnai.assistant.spike

import android.content.Context
import com.pawnai.assistant.speech.vad.Endpointer
import com.pawnai.assistant.speech.vad.SileroVad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Runs the session's VAD + endpointer over the barge-in WAVs (40 ms frames) and logs probabilities. */
class VadFileProbe(private val context: Context) {
    suspend fun run() = withContext(Dispatchers.Default) {
        SpikeLog.i("== VAD file probe ==")
        val vad = SileroVad(context)
        val dir = context.getExternalFilesDir("bargein")!!
        for (f in dir.listFiles { x -> x.name.endsWith("_quiet.wav") }.orEmpty().sortedBy { it.name }) {
            vad.reset()
            val ep = Endpointer()
            val pcm = Pcm.readWavAs16kMono(f)
            val probs = mutableListOf<Float>()
            val events = mutableListOf<String>()
            var i = 0
            while (i + 640 <= pcm.size) {
                val p = vad.prob(pcm.copyOfRange(i, i + 640))
                probs += p
                val e = ep.push(p)
                if (e != Endpointer.Event.NONE) events += "$e@${i / 16}ms"
                i += 640
            }
            SpikeLog.i("${f.name}: max %.2f, events $events".format(probs.maxOrNull() ?: 0f))
            SpikeLog.i("  " + probs.filterIndexed { k, _ -> k % 2 == 0 }.joinToString(" ") { "%.1f".format(it) })
        }
        vad.close()
    }
}
