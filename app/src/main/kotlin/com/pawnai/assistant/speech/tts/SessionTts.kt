package com.pawnai.assistant.speech.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pawnai.assistant.audio.SpeakerRoute
import com.pawnai.assistant.sdk.Lang
import kotlinx.coroutines.CompletableDeferred
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Android TTS on the communication path; [speak] suspends until done or [stop]. */
class SessionTts(context: Context) {
    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val tts = TextToSpeech(context.applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }

    init {
        tts.setAudioAttributes(SpeakerRoute.attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { pending.remove(id)?.complete(Unit) }
            override fun onStop(id: String, interrupted: Boolean) { pending.remove(id)?.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) { pending.remove(id)?.complete(Unit) }
            override fun onError(id: String, code: Int) { pending.remove(id)?.complete(Unit) }
        })
    }

    /** Queue [text]; returns a handle that completes when it has been spoken (or stopped). */
    suspend fun enqueue(text: String, lang: Lang): CompletableDeferred<Unit> {
        val d = CompletableDeferred<Unit>()
        if (!ready.await() || text.isBlank()) { d.complete(Unit); return d }
        val id = UUID.randomUUID().toString()
        pending[id] = d
        tts.language = if (lang == Lang.IT) Locale.ITALIAN else Locale.ENGLISH
        tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), id)
        return d
    }

    fun stop() {
        tts.stop()
        pending.values.forEach { it.complete(Unit) }
        pending.clear()
    }

    fun shutdown() { stop(); tts.shutdown() }
}
