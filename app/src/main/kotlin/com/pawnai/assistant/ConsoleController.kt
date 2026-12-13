package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech

/** Typed input over the shared brain; replies are spoken through the voice chain (assistant path) only when asked. */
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

    /** [speak] = also read the reply out; otherwise it is only recorded as a turn card. */
    suspend fun submit(utterance: String, lang: Lang, speak: Boolean = true) {
        val start = System.nanoTime()
        val turn = brain.handle(utterance, lang) { if (speak) speaker.speak(it, lang) }
        finish(utterance, turn, lang, speak, start)
    }

    /**
     * A `/command` that runs a skill intent directly; [shown] is what the log shows as typed.
     * False = no such intent (nothing recorded).
     */
    suspend fun command(intentId: String, slots: Map<String, Any>, shown: String, lang: Lang, speak: Boolean): Boolean {
        val start = System.nanoTime()
        val turn = brain.command(intentId, slots, shown, lang) { if (speak) speaker.speak(it, lang) } ?: return false
        finish(shown, turn, lang, speak, start)
        return true
    }

    private suspend fun finish(utterance: String, turn: com.pawnai.assistant.brain.Turn, lang: Lang, speak: Boolean, start: Long) {
        val reply = StringBuilder()
        val say = brain.replyLang(turn, lang)
        when (val s = turn.result.speech) {
            is Speech.Text -> { reply.append(s.text); if (speak) speaker.speak(s.text, say, interrupt = true) }
            is Speech.Stream -> s.sentences.collect { reply.append(it).append(' '); if (speak) speaker.speak(it, say) }
            null -> {}
        }
        brain.record(
            TurnEntry(utterance, turn.route, turn.skillId, turn.invocation?.intentId, reply.toString().trim(),
                turn.result.card, (System.nanoTime() - start) / 1_000_000),
        )
    }

    /** Read [text] out now (the core's "repeat"), cutting off whatever this console was saying. */
    fun say(text: String, lang: Lang) = speaker.speak(text, lang, interrupt = true)

    fun close() = voice.shutdown()
}
