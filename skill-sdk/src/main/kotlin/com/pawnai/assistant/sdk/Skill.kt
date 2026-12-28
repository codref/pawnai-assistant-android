package com.pawnai.assistant.sdk

import java.time.Clock
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

data class SkillManifest(
    val id: String,
    val name: Map<Lang, String>,
    /** One line for "what can you do?". Empty = not listed. */
    val summary: Map<Lang, String> = emptyMap(),
    val version: String = "1",
    /**
     * Words or short phrases that say "this is a command for me" however it is phrased ("timer",
     * "sveglia", "che ore"). A trailing `*` matches any ending ("condivi*"); single words of five letters
     * or more also match when misheard ("taimer"). When an utterance misses the fast path but carries a
     * cue, the router asks the intent models for a local tool before handing it to a conversation
     * (pawn-server). Keep them distinctive: each hit costs a model pass.
     */
    val cues: Map<Lang, List<String>> = emptyMap(),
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
    /** COMMAND = picked by the user directly (a `/command`), no matching involved. */
    enum class Source { FAST_PATH, FUZZY, TOOL_CALL, COMMAND }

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

/** Live countdown owned by the app (AlarmManager + HUD), not the system Clock. */
data class TimerInfo(
    val id: String,
    /** Optional user name ("pasta"); null for anonymous timers. */
    val name: String?,
    /** Spoken/display label ("Timer di 5 minuti", "pasta"). */
    val label: String,
    val totalSeconds: Int,
    val remainingSeconds: Int,
    /** Wall-clock end; null while paused or ringing. */
    val endsAtMillis: Long?,
    val paused: Boolean,
    val ringing: Boolean,
    val startedAtMillis: Long,
)

sealed interface TimerEvent {
    data class Fired(val timer: TimerInfo) : TimerEvent
    data class Dismissed(val id: String) : TimerEvent
}

/**
 * App-owned countdown timers. Skills stay JVM-testable; the Android impl persists, schedules exact
 * alarms, and drives the cyberpunk HUD via [timers].
 */
interface TimerService {
    val timers: StateFlow<List<TimerInfo>>
    val events: SharedFlow<TimerEvent>

    /**
     * Start a countdown. [name] is an optional short handle the user can refer to later;
     * [label] is the spoken/display string (defaults to [name] or "Timer").
     */
    suspend fun start(seconds: Int, name: String? = null, label: String? = null): TimerInfo?

    fun list(): List<TimerInfo>

    /**
     * Resolve by id or case-insensitive name. Null [idOrName] picks the sole non-finished timer,
     * or the sole ringing one when any are ringing. Ambiguous → null (caller should ask).
     */
    fun find(idOrName: String? = null): TimerInfo?

    suspend fun cancel(idOrName: String? = null): TimerInfo?
    suspend fun pause(idOrName: String? = null): TimerInfo?
    suspend fun resume(idOrName: String? = null): TimerInfo?
    suspend fun add(seconds: Int, idOrName: String? = null): TimerInfo?
    /**
     * Remove time from a running or paused timer. Remaining is clamped to at least 1 second
     * (does not auto-fire). Null if ringing or [seconds] ≤ 0.
     */
    suspend fun subtract(seconds: Int, idOrName: String? = null): TimerInfo?
    /** Stop a ringing alarm (or the sole ringing timer). */
    suspend fun dismiss(idOrName: String? = null): TimerInfo?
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

    /**
     * First say on [utterance] while this skill holds the floor, before any command is looked for: for
     * a skill that is only taking things in ("ti racconto una cosa"), or that has just asked something
     * whose answer sounds like a command ("ho finito"). Null = route it as usual.
     */
    suspend fun take(utterance: String, ctx: SkillContext): SkillResult? = null

    /** Nobody spoke for as long as the floor was held. Null = let it go. */
    suspend fun silence(ctx: SkillContext): SkillResult? = null

    /**
     * A long utterance is content, never a command, unless a skill says it opens with one: "facciamo una
     * conversazione, vorrei capire…". The hit's slots carry all of [utterance], so nothing said is lost.
     * [text] is normalised like template input. Match only at its start.
     */
    fun opener(text: String, utterance: String, lang: Lang): FastMatch? = null

    /** Generic "stop" while this skill is active. Null = nothing to stop. */
    suspend fun cancel(ctx: SkillContext): SkillResult? = null

    /**
     * Something of this skill keeps running after its turn (playback). A generic "stop" that the floor
     * holder or the last skill did not claim goes to an active skill's [cancel].
     */
    fun active(): Boolean = false

    /**
     * What is going on in this skill, in a few English words for the intent model ("the radio is
     * playing"), so "spegnila" makes sense. No titles or contents. Must be cheap; null = nothing.
     */
    fun situation(ctx: SkillContext): String? = null

    /**
     * Code-level fast path, for matching rules that templates cannot express (a verb plus a target
     * decided by code, or names from settings). [text] is normalised like template input. Tried after
     * raw patterns and before templates; slot values are final (not parsed again).
     */
    fun fastMatch(text: String, lang: Lang): FastMatch? = null

    /**
     * [fastMatch] on the utterance as heard (case and punctuation kept), tried before everything else:
     * for dictated text ("nota: …", "ricordami di …"). A [FastMatch.weak] hit waits until no exact
     * phrase of any skill matched ("segna il parcheggio" is places, "segna il latte" is a note).
     */
    fun rawMatch(utterance: String, lang: Lang): FastMatch? = null
}

/** A [Skill.fastMatch] or [Skill.rawMatch] hit: one of the skill's intent ids and its slot values. */
data class FastMatch(val intentId: String, val slots: Map<String, Any> = emptyMap(), val weak: Boolean = false)

/** Ids the router treats specially. */
object BuiltinIntents {
    const val CANCEL = "core.cancel"
}

/** The Italian or the English wording, by the conversation's language. */
fun SkillContext.t(it: String, en: String): String = if (lang.canonical == Lang.IT) it else en
