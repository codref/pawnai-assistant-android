package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.brain.Route
import com.pawnai.assistant.brain.Router
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.platform.Speaker
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.core.CoreSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock

data class TurnEntry(
    val utterance: String,
    val route: Route,
    val skillId: String?,
    val intentId: String?,
    val reply: String,
    val card: Card?,
    val millis: Long,
)

/**
 * Text-in / speech-out assistant core. The audio pipeline (wake, VAD, STT) will feed [submit]
 * exactly like the console does today.
 */
class AssistantEngine(context: Context) {
    private val app = context.applicationContext
    private val speaker = Speaker(app)
    private val services = Services.of(TimerService::class to AndroidTimerService(app))
    val registry = SkillRegistry(listOf(CoreSkill(), ClockSkill(), TimerSkill()))
    private val router = Router(registry)
    private val mutex = Mutex()

    private val _turns = MutableStateFlow<List<TurnEntry>>(emptyList())
    val turns: StateFlow<List<TurnEntry>> = _turns

    private fun context(lang: Lang) = object : SkillContext {
        override val lang = lang
        override val clock: Clock = Clock.systemDefaultZone()
        override val services = this@AssistantEngine.services
        override fun skills() = registry.manifests()
        override fun announce(text: String) = speaker.speak(text, lang)
    }

    suspend fun submit(utterance: String, lang: Lang) = mutex.withLock {
        val start = System.nanoTime()
        val turn = router.handle(utterance, context(lang))
        val reply = StringBuilder()
        when (val s = turn.result.speech) {
            is Speech.Text -> { reply.append(s.text); speaker.speak(s.text, lang, interrupt = true) }
            is Speech.Stream -> s.sentences.collect { reply.append(it).append(' '); speaker.speak(it, lang) }
            null -> {}
        }
        val entry = TurnEntry(
            utterance, turn.route, turn.skillId, turn.invocation?.intentId, reply.toString().trim(),
            turn.result.card, (System.nanoTime() - start) / 1_000_000,
        )
        _turns.update { it + entry }
    }

    fun close() = speaker.shutdown()
}
