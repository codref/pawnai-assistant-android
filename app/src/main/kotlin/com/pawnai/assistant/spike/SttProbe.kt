package com.pawnai.assistant.spike

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Question: can Android's on-device recognizer consume audio from OUR capture pipeline
 * (RecognizerIntent.EXTRA_AUDIO_SOURCE, API 33) instead of opening the mic itself, and how fast?
 *
 * The probe synthesises known phrases with TTS, streams them in real time through a pipe, then
 * closes the stream (as our VAD would at end of speech) and times the final result.
 */
class SttProbe(private val context: Context) {

    private val phrases = mapOf(
        "it-IT" to listOf("metti un timer di cinque minuti", "che ore sono", "accendi la radio su virgin radio"),
        "en-US" to listOf("set a timer for ten minutes", "what time is it"),
    )

    suspend fun run(tts: SuspendingTts) {
        SpikeLog.i("== STT probe ==")
        val onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        SpikeLog.i("on-device recognizer available: $onDevice; any recognizer: ${SpeechRecognizer.isRecognitionAvailable(context)}")
        if (!onDevice) return

        for ((tag, list) in phrases) {
            val support = withContext(Dispatchers.Main) { checkSupport(tag) }
            SpikeLog.i("[$tag] support: $support")
            tts.setLanguage(Locale.forLanguageTag(tag))
            for (p in list) {
                val wav = File(context.cacheDir, "stt_probe.wav")
                tts.synthesize(p, wav)
                val pcm = Pcm.readWavAs16kMono(wav)
                val r = withContext(Dispatchers.Main) { recognizeStream(tag, pcm) }
                SpikeLog.i("[$tag] \"$p\" → \"${r.text}\" | final ${r.finalMs} ms after end-of-stream, first partial ${r.firstPartialMs} ms after start, audio ${pcm.size / 16} ms${r.error?.let { ", error $it" } ?: ""}")
            }
        }
    }

    private suspend fun checkSupport(tag: String): String {
        val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val d = CompletableDeferred<String>()
        rec.checkRecognitionSupport(intent(tag), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                val installed = tag in s.installedOnDeviceLanguages
                val pending = tag in s.pendingOnDeviceLanguages
                val supported = tag in s.supportedOnDeviceLanguages
                if (!installed && supported && !pending) rec.triggerModelDownload(intent(tag))
                d.complete("installed=$installed pending=$pending supported=$supported")
            }
            override fun onError(error: Int) { d.complete("error $error") }
        })
        val r = withTimeoutOrNull(5000) { d.await() } ?: "timeout"
        rec.destroy()
        return r
    }

    private fun intent(tag: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)

    data class Result(val text: String, val finalMs: Long, val firstPartialMs: Long, val error: Int?)

    private suspend fun recognizeStream(tag: String, pcm: ShortArray): Result = coroutineScope {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        val done = CompletableDeferred<Pair<String, Int?>>()
        val t0 = System.nanoTime()
        var firstPartial = -1L
        var lastPartial = ""
        var eos = 0L
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(b: Bundle) {
                val t = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (t.isNotBlank() && firstPartial < 0) firstPartial = (System.nanoTime() - t0) / 1_000_000
                if (t.isNotBlank()) lastPartial = t
            }
            override fun onResults(b: Bundle) {
                val all = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val final = all.firstOrNull { it.isNotBlank() }.orEmpty()
                done.complete((if (final.isNotBlank()) final else "[partial] $lastPartial") to null)
            }
            override fun onSegmentResults(b: Bundle) {
                val t = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (t.isNotBlank()) lastPartial = t
            }
            override fun onError(error: Int) { done.complete("" to error) }
        })
        rec.startListening(
            intent(tag)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000),
        )
        launch(Dispatchers.IO) {
            FileOutputStream(write.fileDescriptor).use { out ->
                val chunk = 320 // 20 ms
                val padded = ShortArray(16000 * 3 / 10) + pcm + ShortArray(16000 * 3 / 10) // 300 ms silence each side
                var i = 0
                runCatching {
                    while (i < padded.size) {
                        val end = minOf(i + chunk, padded.size)
                        out.write(Pcm.toBytes(padded, i, end))
                        i = end
                        delay(20) // real time, like a live mic
                    }
                }
                eos = System.nanoTime()
            }
            write.close()
        }
        val r = withTimeoutOrNull(15_000) { done.await() } ?: ("" to -1)
        rec.destroy()
        read.close()
        val finalMs = if (eos > 0) (System.nanoTime() - eos) / 1_000_000 else -1
        Result(r.first, finalMs, firstPartial, r.second)
    }
}
