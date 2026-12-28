package com.pawnai.assistant.speech.stt

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.pawnai.assistant.sdk.Lang
import java.io.FileOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * On-device SpeechRecognizer fed with OUR audio (RecognizerIntent.EXTRA_AUDIO_SOURCE). Our VAD
 * decides when speech ends and closes the stream; the answer is the last non-empty result, partial
 * or final (SODA returns an empty final on EOF — see SPIKE-RESULTS).
 */
class StreamingStt(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null
    private var out: FileOutputStream? = null
    private var readSide: ParcelFileDescriptor? = null
    private var writeSide: ParcelFileDescriptor? = null
    private var done = CompletableDeferred<Unit>()
    @Volatile private var best = ""
    private val _partial = MutableStateFlow("")
    val partial: StateFlow<String> = _partial

    /** The recognizer has closed this stream by itself (it does after a pause of its own): what is written now is lost. */
    val closed: Boolean get() = done.isCompleted

    val available get() = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    suspend fun begin(lang: Lang) = withContext(Dispatchers.Main) {
        cancelInternal()
        best = ""
        _partial.value = ""
        done = CompletableDeferred()
        val (r, w) = ParcelFileDescriptor.createPipe()
        readSide = r; writeSide = w; out = FileOutputStream(w.fileDescriptor)
        val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(b: Bundle) = take(b)
            override fun onSegmentResults(b: Bundle) = take(b)
            override fun onResults(b: Bundle) { take(b); done.complete(Unit) }
            override fun onError(e: Int) { done.complete(Unit) }
        })
        rec.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, r)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000),
        )
    }

    private fun take(b: Bundle) {
        val t = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull { it.isNotBlank() } ?: return
        best = t
        _partial.value = t
    }

    /** Feed one PCM16 frame. Safe to call from any thread. */
    fun write(frame: ShortArray) {
        val o = out ?: return
        val bytes = ByteArray(frame.size * 2)
        for (i in frame.indices) { bytes[2 * i] = frame[i].toByte(); bytes[2 * i + 1] = (frame[i].toInt() shr 8).toByte() }
        runCatching { o.write(bytes) }
    }

    /** End of speech: close the stream and return the transcript (empty if nothing was heard). */
    suspend fun finish(timeoutMs: Long = 1500): String {
        // EOF must reach the recognizer: close the stream AND the pipe's write side.
        runCatching { out?.close() }
        runCatching { writeSide?.close() }
        out = null
        // The last partial usually already holds the full text; only wait long if we have nothing.
        withTimeoutOrNull(if (best.isNotBlank()) 350 else timeoutMs) { done.await() }
        val text = best
        withContext(Dispatchers.Main) { cancelInternal() }
        return text
    }

    suspend fun cancel() = withContext(Dispatchers.Main) { cancelInternal() }

    private fun cancelInternal() {
        runCatching { out?.close() }
        out = null
        recognizer?.destroy(); recognizer = null
        runCatching { readSide?.close() }; runCatching { writeSide?.close() }
        readSide = null; writeSide = null
    }
}
