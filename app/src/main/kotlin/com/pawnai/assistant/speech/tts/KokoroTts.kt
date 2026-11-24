package com.pawnai.assistant.speech.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File

/**
 * Kokoro v1.0 (82M) on-device through sherpa-onnx 1.x, with espeak-ng doing the Italian phonemes.
 * The model lives in `<external files>/models/kokoro/` (pushed by scripts/fetch-voice.sh).
 *
 * Measured on the Redmi Note 11 Pro+ (Dimensity 920), see docs/SPIKE-RESULTS.md: fp32 on 4 CPU
 * threads is the fastest setup (RTF ~1.25); int8 is slower (~1.6), and this build has no XNNPACK/NNAPI.
 */
class KokoroTts private constructor(private val tts: OfflineTts) {
    val sampleRate: Int get() = tts.sampleRate()

    /** Blocking; call off the main thread. */
    fun generateAll(text: String, speaker: Int, speed: Float = 1f): FloatArray = tts.generate(text, speaker, speed).samples

    fun release() = tts.release()

    companion object {
        fun dir(context: Context) = File(context.getExternalFilesDir(null), "models/kokoro")
        private fun model(context: Context) =
            listOf("model.onnx", "model.int8.onnx").map { File(dir(context), it) }.firstOrNull { it.exists() }

        fun available(context: Context) = model(context) != null && File(dir(context), "voices.bin").exists()

        /** Loads the model (~1.5 s); call off the main thread. */
        fun load(context: Context, lang: String = "it", threads: Int = 4): KokoroTts {
            val d = dir(context)
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = model(context)!!.path,
                        voices = File(d, "voices.bin").path,
                        tokens = File(d, "tokens.txt").path,
                        dataDir = File(d, "espeak-ng-data").path,
                        // English and Chinese read from lexicons; every other language goes through
                        // espeak-ng (bundled in sherpa-onnx 1.x, dropped in 2.x) using [lang].
                        lexicon = if (lang == "en") File(d, "lexicon-us-en.txt").path else "",
                        lang = lang,
                    ),
                    numThreads = threads,
                    debug = false,
                    provider = "cpu",
                ),
                maxNumSentences = 1,
            )
            return KokoroTts(OfflineTts(null, config))
        }
    }
}
