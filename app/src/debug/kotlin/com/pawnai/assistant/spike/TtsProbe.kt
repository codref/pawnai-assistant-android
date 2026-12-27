package com.pawnai.assistant.spike

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeout

/** A TextToSpeech wrapper whose calls suspend until the utterance is done. */
class SuspendingTts private constructor(private val tts: TextToSpeech) {
    private val pending = mutableMapOf<String, CompletableDeferred<Unit>>()
    var firstAudioMs: Long = -1
        private set
    private var startedAt = 0L

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { synchronized(pending) { pending.remove(id) }?.complete(Unit) }
            override fun onStop(id: String, interrupted: Boolean) { synchronized(pending) { pending.remove(id) }?.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) { synchronized(pending) { pending.remove(id) }?.completeExceptionally(IllegalStateException("TTS error")) }
            override fun onError(id: String, code: Int) { synchronized(pending) { pending.remove(id) }?.completeExceptionally(IllegalStateException("TTS error $code")) }
            override fun onAudioAvailable(id: String, audio: ByteArray) {}
            override fun onBeginSynthesis(id: String, rate: Int, fmt: Int, ch: Int) {
                if (firstAudioMs < 0) firstAudioMs = (System.nanoTime() - startedAt) / 1_000_000
            }
        })
    }

    private fun track(): Pair<String, CompletableDeferred<Unit>> {
        val id = UUID.randomUUID().toString()
        val d = CompletableDeferred<Unit>()
        synchronized(pending) { pending[id] = d }
        firstAudioMs = -1
        startedAt = System.nanoTime()
        return id to d
    }

    fun setLanguage(locale: Locale) = tts.setLanguage(locale)
    fun setAttributes(attrs: AudioAttributes) = tts.setAudioAttributes(attrs)

    suspend fun speak(text: String) {
        val (id, d) = track()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
        withTimeout(20_000) { d.await() }
    }

    /** Start speaking and return immediately; the Deferred completes when done or stopped. */
    fun speakAsync(text: String): Deferred<Unit> {
        val (id, d) = track()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
        return d
    }

    fun stop() = tts.stop()

    suspend fun synthesize(text: String, out: File) {
        val (id, d) = track()
        tts.synthesizeToFile(text, Bundle(), out, id)
        withTimeout(20_000) { d.await() }
    }

    fun shutdown() = tts.shutdown()

    companion object {
        suspend fun create(context: Context): SuspendingTts {
            val ready = CompletableDeferred<Int>()
            val tts = TextToSpeech(context.applicationContext) { ready.complete(it) }
            val status = withTimeout(10_000) { ready.await() }
            check(status == TextToSpeech.SUCCESS) { "TTS init failed: $status" }
            return SuspendingTts(tts)
        }
    }
}
