package com.pawnai.assistant.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import com.pawnai.assistant.sdk.Lang
import java.util.Locale
import java.util.UUID

/** Android system TTS (Google neural voices offline where installed). */
class Speaker(context: Context) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(context.applicationContext, this)
    @Volatile private var ready = false

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
    }

    fun speak(text: String, lang: Lang, interrupt: Boolean = false) {
        if (!ready || text.isBlank()) return
        tts.language = if (lang == Lang.IT) Locale.ITALIAN else Locale.ENGLISH
        tts.speak(text, if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
    }

    fun stop() = tts.stop()
    fun shutdown() = tts.shutdown()
}
