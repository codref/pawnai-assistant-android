package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.brain.Route
import com.pawnai.assistant.brain.Router
import com.pawnai.assistant.brain.Turn
import com.pawnai.assistant.llm.GemmaToolSelector
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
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
    val voice: Boolean = false,
    val atMillis: Long = System.currentTimeMillis(),
)

/**
 * Process-wide assistant brain: skills, router (fast path → Gemma → fallback) and the turn log.
 * Shared by the text console and the voice session; speech output is the caller's job.
 */
class AssistantBrain(context: Context) {
    private val app = context.applicationContext
    val server = com.pawnai.assistant.settings.ServerSettings(app)
    private val services = Services.of(
        com.pawnai.assistant.skills.pawn.PawnServerSettings::class to server,
        TimerService::class to AndroidTimerService(app),
        com.pawnai.assistant.sdk.HandsFreeControl::class to com.pawnai.assistant.handsfree.AndroidHandsFreeControl(app),
        com.pawnai.assistant.sdk.PhoneBridgeControl::class to com.pawnai.assistant.bridge.AndroidPhoneBridgeControl(app),
        com.pawnai.assistant.skills.pawn.PawnAccess::class to (app as PawnApp).access,
    )
    private val pawn = com.pawnai.assistant.skills.pawn.PawnSkill().apply {
        relockOnReset = { (app as PawnApp).access.lock() } // the end of the conversation closes full access
    }
    val registry = SkillRegistry(
        listOf(
            CoreSkill(), ClockSkill(), TimerSkill(),
            com.pawnai.assistant.skills.handsfree.HandsFreeSkill(),
            com.pawnai.assistant.skills.phone.PhoneSkill(),
            pawn,
        ),
    )
    val llm: GemmaToolSelector? = GemmaToolSelector.modelFile(app).takeIf { it.exists() }
        ?.let { GemmaToolSelector(app, it, registry) }
    private val router = Router(registry, llm)
    private val mutex = Mutex()

    private val _turns = MutableStateFlow<List<TurnEntry>>(emptyList())
    val turns: StateFlow<List<TurnEntry>> = _turns

    val floorHolder: String? get() = router.floorHolder
    val floorListenMs: Long get() = router.floorListenMs
    /** Nobody spoke in the follow-up window: an open pawn conversation (and its full access) ends too. */
    fun floorTimedOut() {
        if (router.floorHolder == "pawn") pawn.reset()
        router.floorTimedOut()
    }

    /**
     * Headphones session: open a fresh pawn-server conversation that holds the floor from the first
     * word (no "parliamo", no Gemma detour). Local commands still run locally. False = no server.
     */
    suspend fun beginConversation(): Boolean = mutex.withLock {
        if (!server.configured) return@withLock false
        pawn.reset()
        router.hold("pawn", com.pawnai.assistant.skills.pawn.PawnSkill.FOLLOW_UP_MS)
        true
    }

    /** Close the session's conversation: the next session starts a new one. */
    suspend fun endConversation() = mutex.withLock {
        pawn.reset()
        router.floorTimedOut()
    }

    fun context(lang: Lang, announce: (String) -> Unit) = object : SkillContext {
        override val lang = lang
        override val clock: Clock = Clock.systemDefaultZone()
        override val services = this@AssistantBrain.services
        override fun skills() = registry.manifests()
        override fun announce(text: String) = announce(text)
    }

    suspend fun handle(utterance: String, lang: Lang, announce: (String) -> Unit = {}): Turn =
        mutex.withLock {
            // Misses go to pawn-server when configured; otherwise Gemma's own words answer them.
            router.fallbackSkillId = if (server.configured) "pawn" else null
            router.handle(utterance, context(lang, announce))
        }

    fun record(entry: TurnEntry) = _turns.update { it + entry }
}
