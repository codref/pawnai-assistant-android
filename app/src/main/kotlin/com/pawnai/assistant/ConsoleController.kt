package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech

/** Text console over the shared brain: typed input, spoken output through the voice chain (assistant path). */
class ConsoleController(context: Context, private val brain: AssistantBrain) {
    private val app = context.applicationContext as PawnApp
    private val voice = com.pawnai.assistant.voice.VoiceOutput(
        app.voices, app.voiceSettings,
        android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
            .build(),
    )
    private val speaker = object {
        fun speak(text: String, lang: Lang, interrupt: Boolean = false) {
            if (interrupt) voice.stop()
            voice.enqueue(text, lang)
        }
    }

    suspend fun submit(utterance: String, lang: Lang) {
        val start = System.nanoTime()
        val turn = brain.handle(utterance, lang) { speaker.speak(it, lang) }
        val reply = StringBuilder()
        val say = brain.replyLang(turn, lang)
        when (val s = turn.result.speech) {
            is Speech.Text -> { reply.append(s.text); speaker.speak(s.text, say, interrupt = true) }
            is Speech.Stream -> s.sentences.collect { reply.append(it).append(' '); speaker.speak(it, say) }
            null -> {}
        }
        brain.record(
            TurnEntry(utterance, turn.route, turn.skillId, turn.invocation?.intentId, reply.toString().trim(),
                turn.result.card, (System.nanoTime() - start) / 1_000_000),
        )
    }

    fun close() = voice.shutdown()
}
