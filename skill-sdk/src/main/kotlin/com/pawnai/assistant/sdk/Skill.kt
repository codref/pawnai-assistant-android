package com.pawnai.assistant.sdk

import kotlinx.coroutines.flow.Flow
import java.time.Clock
import kotlin.reflect.KClass

data class SkillManifest(
    val id: String,
    val name: Map<Lang, String>,
    /** One line for "what can you do?". Empty = not listed. */
    val summary: Map<Lang, String> = emptyMap(),
    val version: String = "1",
) {
    fun name(lang: Lang) = name[lang] ?: name.values.first()
}

/** A resolved request for a skill. Slot values are already parsed and validated. */
data class Invocation(
    val skillId: String,
    val intentId: String,
    val slots: Map<String, Any>,
    val lang: Lang,
    val utterance: String,
    val source: Source,
) {
    enum class Source { FAST_PATH, FUZZY, TOOL_CALL }

    inline fun <reified T : Any> slot(name: String): T? = slots[name] as? T
    inline fun <reified T : Any> require(name: String): T =
        slots[name] as? T ?: error("Slot '$name' missing in $intentId")
}

sealed interface Speech {
    data class Text(val text: String) : Speech
    /** Sentences spoken as they arrive (server answers, LLM rephrasing). */
    class Stream(val sentences: Flow<String>) : Speech
}

/** Visual cards. The app renders them; skills stay UI-toolkit free and JVM-testable. */
sealed interface Card {
    data class Countdown(val id: String, val label: String, val totalSeconds: Int, val startedAtMillis: Long) : Card
    data class Message(val title: String, val body: String) : Card
}

sealed interface Floor {
    /** Nothing changes. */
    data object Keep : Floor
    /** Route every following utterance to this skill's [Skill.converse] for up to [listenMs] of silence. */
    data class Hold(val listenMs: Long) : Floor
    data object Release : Floor
}

data class SkillResult(
    val speech: Speech? = null,
    val card: Card? = null,
    val floor: Floor = Floor.Keep,
    /** Close the voice session after speaking (no follow-up window). */
    val endSession: Boolean = false,
) {
    companion object {
        fun say(text: String, card: Card? = null) = SkillResult(Speech.Text(text), card)
        val Silent = SkillResult()
    }
}

/** Typed service locator: platform capabilities a skill may need (timers, network, secrets…). */
class Services(private val map: Map<KClass<*>, Any> = emptyMap()) {
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(type: KClass<T>): T? = map[type] as T?
    inline fun <reified T : Any> get(): T? = get(T::class)

    companion object {
        fun of(vararg entries: Pair<KClass<*>, Any>) = Services(entries.toMap())
    }
}

/** System timer (the app hands it to the Clock app so it survives reboots and Doze). */
interface TimerService {
    suspend fun startTimer(seconds: Int, label: String): Boolean
}

/** Hands-free ("hey pawn") switch. Turning it on can fail when the app is not in the foreground. */
interface HandsFreeControl {
    fun isOn(): Boolean
    /** Returns false if the change could not be applied now. */
    fun set(on: Boolean): Boolean
}

/**
 * Phone-bridge sharing switches (what the phone pushes to pawn-server). Categories are the wire
 * names: call, sms, notification, location, status.
 */
interface PhoneBridgeControl {
    fun status(): PhoneShareStatus
    /** Master switch. Returns false if it could not be turned on (phone not registered with the server). */
    fun setEnabled(on: Boolean): Boolean
    /** Returns false if [category] could not be turned on (permission missing, not registered, unknown). */
    fun setCategory(category: String, on: Boolean): Boolean

    companion object {
        val CATEGORIES = listOf("call", "sms", "notification", "location", "status")
    }
}

data class PhoneShareStatus(
    val registered: Boolean,
    val enabled: Boolean,
    /** Categories switched on (they only flow while [enabled]). */
    val categories: Set<String>,
)

interface SkillContext {
    val lang: Lang
    val clock: Clock
    val services: Services
    /** Manifests of the enabled skills (for help / discovery). */
    fun skills(): List<SkillManifest>
    /** Speak later, when the assistant is idle (timer done, server notification…). */
    fun announce(text: String)
}

/**
 * A skill. Implementations should be pure Kotlin: platform access goes through [SkillContext.services],
 * which keeps every skill unit-testable on the JVM with the skill-testkit.
 */
interface Skill {
    val manifest: SkillManifest
    /** Intent ids must be prefixed with the skill id: "timer.set". */
    val intents: List<IntentSpec>

    suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult

    /** Called for every utterance while this skill holds the floor and no intent matched. */
    suspend fun converse(text: String, ctx: SkillContext): SkillResult = SkillResult(floor = Floor.Release)

    /**
     * [converse] as a step of the reply chain: null = "I can't answer right now" (server unreachable),
     * so the router tries the next backend. Skills that cannot fail just converse.
     */
    suspend fun tryConverse(text: String, ctx: SkillContext): SkillResult? = converse(text, ctx)

    /** Generic "stop" while this skill is active. Null = nothing to stop. */
    suspend fun cancel(ctx: SkillContext): SkillResult? = null
}

/** Ids the router treats specially. */
object BuiltinIntents {
    const val CANCEL = "core.cancel"
}
