package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.platform.Speaker
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech

/** Text console over the shared brain: typed input, spoken output on the media stream. */
class ConsoleController(context: Context, private val brain: AssistantBrain) {
    private val speaker = Speaker(context)

    suspend fun submit(utterance: String, lang: Lang) {
        val start = System.nanoTime()
        val turn = brain.handle(utterance, lang) { speaker.speak(it, lang) }
        val reply = StringBuilder()
        when (val s = turn.result.speech) {
            is Speech.Text -> { reply.append(s.text); speaker.speak(s.text, lang, interrupt = true) }
            is Speech.Stream -> s.sentences.collect { reply.append(it).append(' '); speaker.speak(it, lang) }
            null -> {}
        }
        brain.record(
            TurnEntry(utterance, turn.route, turn.skillId, turn.invocation?.intentId, reply.toString().trim(),
                turn.result.card, (System.nanoTime() - start) / 1_000_000),
        )
    }

    fun close() = speaker.shutdown()
}
