package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.BuiltinIntents
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotSpec
import com.pawnai.assistant.sdk.Text
import com.pawnai.assistant.sdk.ToolSchemas

/** What a [ToolSelector] decided for an utterance. */
sealed interface Selection {
    /** A validated tool call (see [com.pawnai.assistant.sdk.ToolSchemas.decode]). */
    data class Call(val invocation: Invocation) : Selection
    /** No tool fits; the model answered in words. */
    data class Reply(val text: String) : Selection
    /** Nothing usable, and why ("unknown", "timer.set: missing duration"). */
    data class None(val why: String) : Selection
    /** The command is clear but required [slot] was not said: the router asks for it. */
    data class Incomplete(val invocation: Invocation, val slot: SlotSpec, val why: String) : Selection

    companion object {
        fun of(decoded: ToolSchemas.Decoded): Selection = when (decoded) {
            is ToolSchemas.Decoded.Ok -> Call(decoded.invocation)
            is ToolSchemas.Decoded.Incomplete ->
                if (decoded.slot.ask.isEmpty()) None(decoded.why) else Incomplete(decoded.invocation, decoded.slot, decoded.why)
            is ToolSchemas.Decoded.Bad -> None(decoded.why)
        }
    }
}

/**
 * Picks a tool for utterances the fast path did not understand. Implemented by the on-device LLM
 * (function calling over [com.pawnai.assistant.sdk.ToolSchemas]).
 * Null = no opinion and no reason to give; prefer [Selection.None].
 */
fun interface ToolSelector {
    suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Selection?

    /** [select] with what is going on ("the radio is playing; last command: radio.play"), for models that use it. */
    suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry, now: String): Selection? =
        select(utterance, lang, registry)
}

/** What one backend of the reply chain made of an utterance. */
sealed interface Reply {
    /** Run a local skill (the on-device LLM picked a tool). */
    data class Call(val invocation: Invocation) : Reply
    /** Run a local skill once the user has said [slot]. */
    data class Ask(val invocation: Invocation, val slot: SlotSpec, val why: String) : Reply
    /** Speak these words (the on-device LLM answered without a tool). */
    data class Words(val text: String) : Reply
    /** A conversational skill (pawn-server) answered; its floor rules apply. */
    data class Converse(val skillId: String, val result: SkillResult) : Reply
    /** Could not answer ([why]): try the next backend. */
    data class Declined(val why: String = "declined") : Reply
}

/**
 * One way of answering what no local skill matched: the phone's LLM or pawn-server. The user orders
 * and toggles them (Settings → Brain), like the voices.
 */
interface ReplyBackend {
    val id: String
    /** The skill this backend talks through, if any (so a call to it counts as this backend). */
    val skillId: String? get() = null
    /** Fast enough to ask about any request before a conversation gets it, cue or not. */
    val quick: Boolean get() = false
    /** Why this backend cannot answer now, or null. Must be cheap (no network). */
    fun unavailable(ctx: SkillContext): String? = null
    /** [now]: see [ToolSelector.select]. */
    suspend fun reply(utterance: String, ctx: SkillContext, registry: SkillRegistry, now: String): Reply
}

/** The on-device LLM: a tool call runs a local skill, otherwise its own words. */
class SelectorBackend(
    override val id: String,
    private val selector: ToolSelector,
    override val quick: Boolean = false,
    private val availability: (SkillContext) -> String? = { null },
) : ReplyBackend {
    override fun unavailable(ctx: SkillContext) = availability(ctx)
    override suspend fun reply(utterance: String, ctx: SkillContext, registry: SkillRegistry, now: String): Reply =
        when (val s = selector.select(utterance, ctx.lang, registry, now)) {
            is Selection.Call -> Reply.Call(s.invocation)
            is Selection.Reply -> if (s.text.isBlank()) Reply.Declined() else Reply.Words(s.text)
            is Selection.Incomplete -> Reply.Ask(s.invocation, s.slot, s.why)
            is Selection.None -> Reply.Declined(s.why)
            null -> Reply.Declined()
        }
}

/** A conversational skill as a backend (pawn-server through the pawn skill). */
class SkillBackend(
    override val id: String,
    override val skillId: String,
    private val availability: (SkillContext) -> String? = { null },
) : ReplyBackend {
    override fun unavailable(ctx: SkillContext) = availability(ctx)
    override suspend fun reply(utterance: String, ctx: SkillContext, registry: SkillRegistry, now: String): Reply {
        val skill = registry.skill(skillId) ?: return Reply.Declined()
        return skill.tryConverse(utterance, ctx)?.let { Reply.Converse(skillId, it) } ?: Reply.Declined()
    }
}

/** How a turn was resolved: useful for the HUD, logs and latency metrics. */
enum class Route { FLOOR_INTENT, FLOOR_LOCAL, FLOOR_CONVERSE, FAST_PATH, FUZZY, TOOL_CALL, LLM_REPLY, FALLBACK, ASK, ANSWER, UNKNOWN, EMPTY, COMMAND }

data class Turn(
    val route: Route,
    val skillId: String?,
    val invocation: Invocation?,
    val result: SkillResult,
    /** The chain backend that answered, if the chain ran. */
    val backend: String? = null,
    /** Backends passed over on the way, with the reason ("pawn: unreachable"). */
    val skipped: List<String> = emptyList(),
    /** What the local-first pass did: the cue it saw or not, and what each selector said. For [TurnLog]. */
    val localFirst: List<String> = emptyList(),
    /** Which rule decided, for [TurnLog]: "short-command", "long-content", "opener+content", "dictated", "telling"… */
    val rule: String = "",
)

/**
 * Turn routing, in order:
 * 1. a skill holding the floor (conversation mode) gets its own intents; then a fast-path command
 *    for another skill (exact, or a fuzzy STT slip of a whole phrase) runs locally without dropping
 *    the floor ("che ore sono" mid-chat); then a cued command (see below); everything else is
 *    [Skill.tryConverse]. When that cannot answer (server down) the rest of the chain gets a go.
 *    A generic "stop" always works and releases the floor;
 * 2. the deterministic fast path over every skill. Local skills therefore always stay local;
 * 3. the reply [chain], in the user's order: the first available backend that does not decline;
 * 4. "I didn't understand".
 *
 * Local first: before a conversational backend (pawn-server) gets an utterance, the chain's tool
 * selectors are asked, and only a call into a local skill counts. All of them when it mentions, or
 * sounds like, a local skill's [com.pawnai.assistant.sdk.SkillManifest.cues] ("metti un taimer");
 * without a cue only the [ReplyBackend.quick] ones, and none mid-conversation, so talk stays fast.
 *
 * Length decides the role: up to [maxCommandWords] words an utterance can be a command; longer than
 * that it is something being told, and a command phrase inside it means nothing ("ho messo un timer ma
 * poi il server si è fermato…"). Long speech goes to whoever holds the floor, else to the conversation.
 * Two exceptions, both explicit: dictation ("nota: …") and a command at its very start that takes the
 * rest along ([Skill.opener]). Tool selectors may answer it in words, never with a command.
 *
 * Questions: a command a model understood but for one required slot is asked about ("Per quanto
 * tempo?", [Route.ASK]), and so is one with [com.pawnai.assistant.sdk.IntentSpec.confirm]. The next
 * utterance, within [ANSWER_MS], is the answer ([Route.ANSWER]) unless it is a command of its own or
 * does not fit; then the question is dropped. "Lascia perdere" drops only the question.
 *
 * Not thread-safe: the assistant handles one turn at a time.
 */
class Router(
    val registry: SkillRegistry,
    /** Mutable: the app rebuilds it when the Brain settings change. */
    var chain: List<ReplyBackend> = emptyList(),
    /** Longer than this is content, not a command (12, as on the Linux assistant). 0 = no limit. */
    private val maxCommandWords: Int = MAX_COMMAND_WORDS,
) {
    var floorHolder: String? = null
        private set
    var floorListenMs: Long = 0
        private set
    private var lastActive: String? = null

    suspend fun handle(utterance: String, ctx: SkillContext): Turn {
        asked.clear()
        tried.clear()
        val turn = when {
            utterance.isBlank() -> route(utterance, ctx)
            else -> taken(utterance, ctx) ?: if (isLong(utterance, ctx.lang)) content(utterance, ctx) else answer(utterance, ctx) ?: route(utterance, ctx)
        }
        turn.invocation?.let { lastCommand = it.intentId to ctx.clock.millis() }
        return turn.copy(localFirst = tried.toList(), rule = turn.rule.ifEmpty { RULES.getValue(turn.route) })
    }

    fun isLong(utterance: String, lang: Lang): Boolean =
        maxCommandWords > 0 && Text.stripFillers(Text.normalize(utterance), lang).split(' ').size > maxCommandWords

    /** The floor holder's first say ([Skill.take]). */
    private suspend fun taken(utterance: String, ctx: SkillContext): Turn? {
        val holder = floorHolder?.let(registry::skill) ?: return null
        val result = holder.take(utterance, ctx) ?: return null
        pending = null
        return apply(Route.FLOOR_CONVERSE, holder, null, result).copy(rule = "telling")
    }

    /**
     * Nobody spoke while the floor was held: its holder may have something to say about that ("È tutto?").
     * Null = nothing; the audio loop closes the window.
     */
    suspend fun silence(ctx: SkillContext): Turn? {
        val holder = floorHolder?.let(registry::skill) ?: return null
        val result = holder.silence(ctx) ?: return null
        return apply(Route.FLOOR_CONVERSE, holder, null, result).copy(rule = "silence")
    }

    /** A long utterance: something being told (see the class doc). */
    private suspend fun content(utterance: String, ctx: SkillContext): Turn {
        val lang = ctx.lang
        pending = null // this is not its answer
        val local = if (floorHolder != null) Route.FLOOR_LOCAL else Route.FAST_PATH
        registry.matcher.matchDictated(utterance, lang)?.let { return run(local, it.toInvocation(lang, utterance), ctx).copy(rule = "dictated") }
        registry.matcher.matchOpener(utterance, lang)?.let { m ->
            val route = if (m.skillId == floorHolder) Route.FLOOR_INTENT else local
            return run(route, m.toInvocation(lang, utterance), ctx).copy(rule = "opener+content")
        }
        val skipped = mutableListOf<String>()
        val holder = floorHolder?.let(registry::skill)
        holder?.tryConverse(utterance, ctx)?.let { return apply(Route.FLOOR_CONVERSE, holder, null, it).copy(rule = LONG) }
        if (holder != null) skipped += "${chain.firstOrNull { it.skillId == holder.manifest.id }?.id ?: holder.manifest.id}: unreachable"
        // The conversation first, whatever the order: this is talk. A model on the phone may still answer it.
        val rest = chain.filter { holder == null || it.skillId != holder.manifest.id }.sortedBy { it.skillId == null }
        for (backend in rest) {
            backend.unavailable(ctx)?.let { why -> skipped += "${backend.id}: $why"; continue }
            val turn = when (val reply = backend.reply(utterance, ctx, registry, now(ctx))) {
                is Reply.Words -> Turn(Route.LLM_REPLY, null, null, SkillResult.say(reply.text))
                is Reply.Converse -> registry.skill(reply.skillId)?.let { apply(Route.FALLBACK, it, null, reply.result) }
                is Reply.Declined -> { skipped += "${backend.id}: ${reply.why}"; null }
                is Reply.Call -> { skipped += "${backend.id}: picked ${reply.invocation.intentId} from long speech"; null }
                is Reply.Ask -> { skipped += "${backend.id}: ${reply.why}"; null }
            }
            if (turn != null) return turn.copy(backend = backend.id, skipped = skipped, rule = LONG)
        }
        // Nobody took it: whoever should have says why.
        val talker = holder ?: rest.firstNotNullOfOrNull { it.skillId }?.let(registry::skill)
        val turn = if (talker != null) apply(Route.FLOOR_CONVERSE, talker, null, talker.converse(utterance, ctx)) else unknown(lang)
        return turn.copy(skipped = skipped, rule = LONG)
    }

    private fun unknown(lang: Lang) =
        Turn(Route.UNKNOWN, null, null, SkillResult.say(if (lang.canonical == Lang.IT) "Scusa, non ho capito." else "Sorry, I didn't get that."))

    /** A question put to the user: the [slot] of [call] that is missing, or (null) whether to run it. */
    private class Pending(val call: Invocation, val slot: SlotSpec?, val backend: String, val untilMillis: Long)
    private var pending: Pending? = null
    private var lastCommand: Pair<String, Long>? = null

    private fun ask(call: Invocation, slot: SlotSpec?, question: Map<Lang, String>, backend: String, ctx: SkillContext): Turn {
        pending = Pending(call, slot, backend, ctx.clock.millis() + ANSWER_MS)
        return Turn(Route.ASK, call.skillId, null, SkillResult.say(question.getValue(ctx.lang.canonical)), backend)
    }

    /** [utterance] as the answer to the [pending] question; null = it is not one, route it. */
    private suspend fun answer(utterance: String, ctx: SkillContext): Turn? {
        val p = pending ?: return null
        pending = null
        if (ctx.clock.millis() > p.untilMillis) return null
        val command = registry.matcher.match(utterance, ctx.lang)?.takeIf { !it.fuzzy }?.intent?.id
        val words = Text.stripFillers(Text.normalize(utterance), ctx.lang)
        if (command == BuiltinIntents.CANCEL || p.slot == null && words in NO) {
            return Turn(Route.ANSWER, p.call.skillId, null, SkillResult.say(if (ctx.lang.canonical == Lang.IT) "Va bene, lascio stare." else "OK, never mind."))
        }
        if (command != null) return null
        val call = when {
            p.slot == null -> p.call.takeIf { words in YES }
            else -> (p.slot.type.parse(utterance, ctx.lang) ?: p.slot.type.find(utterance, ctx.lang))
                ?.let { p.call.copy(slots = p.call.slots + (p.slot.name to it)) }
        } ?: return null
        return run(Route.ANSWER, call, ctx).copy(backend = p.backend)
    }

    /** Run a call a model picked, after asking when the intent wants it. */
    private suspend fun runPicked(call: Invocation, backend: String, ctx: SkillContext): Turn {
        val confirm = registry.skill(call.skillId)?.intents?.firstOrNull { it.id == call.intentId }?.confirm.orEmpty()
        return if (confirm.isEmpty()) run(Route.TOOL_CALL, call, ctx).copy(backend = backend)
        else ask(call, null, confirm, backend, ctx)
    }

    /** What is going on, for the selectors (see [ToolSelector.select]). Empty = nothing. */
    private fun now(ctx: SkillContext): String {
        val last = lastCommand?.takeIf { ctx.clock.millis() - it.second < RECENT_MS }?.let { "last command: ${it.first}" }
        return (registry.skills.mapNotNull { it.situation(ctx) } + listOfNotNull(last)).joinToString("; ")
    }

    private suspend fun route(utterance: String, ctx: SkillContext): Turn {
        val lang = ctx.lang
        if (utterance.isBlank()) return Turn(Route.EMPTY, null, null, SkillResult.Silent)

        floorHolder?.let { holderId ->
            val holder = registry.skill(holderId)
            if (holder == null) {
                floorHolder = null
            } else {
                val own = holder.intents.map { it.id }.toSet() + BuiltinIntents.CANCEL
                val m = registry.matcher.match(utterance, lang, only = own)
                if (m != null && !m.fuzzy) return run(Route.FLOOR_INTENT, m.toInvocation(lang, utterance), ctx)
                val local = registry.matcher.match(utterance, lang)
                if (local != null) return run(Route.FLOOR_LOCAL, local.toInvocation(lang, utterance), ctx)
                localFirst(utterance, ctx, holderId, talking = true)?.let { return it }
                holder.tryConverse(utterance, ctx)?.let { return apply(Route.FLOOR_CONVERSE, holder, null, it) }
                // The holder (pawn-server) can't answer: let the rest of the chain try, else say why.
                val skipped = mutableListOf("${chain.firstOrNull { it.skillId == holderId }?.id ?: holderId}: unreachable")
                chain(utterance, ctx, exclude = holderId, skipped)?.let { return it }
                return apply(Route.FLOOR_CONVERSE, holder, null, holder.converse(utterance, ctx))
                    .copy(skipped = skipped)
            }
        }

        registry.matcher.match(utterance, lang)?.let { m ->
            return run(if (m.fuzzy) Route.FUZZY else Route.FAST_PATH, m.toInvocation(lang, utterance), ctx)
        }

        val skipped = mutableListOf<String>()
        val firstUp = chain.firstOrNull { it.unavailable(ctx) == null }
        firstUp?.skillId?.let { conv -> localFirst(utterance, ctx, conv, talking = false)?.let { return it } }
        chain(utterance, ctx, exclude = null, skipped)?.let { return it }

        return unknown(lang).copy(skipped = skipped)
    }

    /**
     * The local-first pass (see the class doc): ask the chain's tool selectors about an utterance
     * before [conversational] gets it ([talking] = it already holds the floor). Only a call into a local skill runs now; any other reply is kept
     * in [asked], so if the chain reaches that backend later it answers without a second model run.
     */
    private suspend fun localFirst(utterance: String, ctx: SkillContext, conversational: String, talking: Boolean): Turn? {
        val cue = registry.cuedSkill(utterance, ctx.lang, exclude = remoteSkills + conversational)
        tried += "cue: ${cue ?: "none"}"
        if (cue == null && talking) return null
        for (backend in chain) {
            if (backend.skillId != null || cue == null && !backend.quick) continue
            backend.unavailable(ctx)?.let { why -> tried += "${backend.id}: $why"; continue }
            val reply = backend.reply(utterance, ctx, registry, now(ctx))
            fun local(call: Invocation) =
                call.skillId !in remoteSkills && call.skillId != conversational && registry.skill(call.skillId) != null
            if (reply is Reply.Call && local(reply.invocation)) return runPicked(reply.invocation, backend.id, ctx).copy(rule = "cued-model")
            if (reply is Reply.Ask && local(reply.invocation)) {
                tried += "${backend.id}: ${reply.why}"
                return ask(reply.invocation, reply.slot, reply.slot.ask, backend.id, ctx)
            }
            asked[backend.id] = reply
            tried += "${backend.id}: " + when (reply) {
                is Reply.Call -> "picked ${reply.invocation.intentId}"
                is Reply.Ask -> reply.why
                is Reply.Declined -> reply.why
                else -> "answered in words"
            }
        }
        return null
    }

    /** Replies the local-first pass already got this turn, by backend id (the chain reuses them). */
    private val asked = mutableMapOf<String, Reply>()

    /** This turn's [Turn.localFirst]. */
    private val tried = mutableListOf<String>()

    /** Adds every backend it passes over to [skipped], also when none answers. */
    private suspend fun chain(utterance: String, ctx: SkillContext, exclude: String?, skipped: MutableList<String>): Turn? {
        val usable = chain.filter { exclude == null || it.skillId != exclude }
        for (backend in usable) {
            backend.unavailable(ctx)?.let { why -> skipped += "${backend.id}: $why"; continue }
            val reply = asked[backend.id] ?: backend.reply(utterance, ctx, registry, now(ctx))
            var why = "declined"
            val turn = when (reply) {
                is Reply.Call -> {
                    // A tool call into a remote skill (Gemma's "ask pawn") only counts while that
                    // skill's backend is enabled and up; otherwise this backend declined.
                    val target = reply.invocation.skillId
                    val via = chain.firstOrNull { it.skillId == target }
                    val blocked = target == exclude || registry.skill(target) == null ||
                        (target in remoteSkills && (via == null || via !in usable || via.unavailable(ctx) != null))
                    if (blocked) { why = "picked ${reply.invocation.intentId}, not available"; null } else runPicked(reply.invocation, backend.id, ctx)
                }
                is Reply.Ask -> if (reply.invocation.skillId in remoteSkills || reply.invocation.skillId == exclude) { why = reply.why; null } else {
                    tried += "${backend.id}: ${reply.why}"
                    ask(reply.invocation, reply.slot, reply.slot.ask, backend.id, ctx)
                }
                is Reply.Words -> Turn(Route.LLM_REPLY, null, null, SkillResult.say(reply.text))
                is Reply.Converse -> registry.skill(reply.skillId)?.let { apply(Route.FALLBACK, it, null, reply.result) }
                is Reply.Declined -> { why = reply.why; null }
            }
            if (turn != null) return turn.copy(backend = backend.id, skipped = skipped)
            skipped += "${backend.id}: $why"
        }
        return null
    }

    /**
     * Skills that talk to a remote backend (pawn). A tool call into one only runs while its backend is
     * enabled and available, so turning "Pawn" off in Brain keeps everything on the phone.
     */
    var remoteSkills: Set<String> = emptySet()

    /**
     * Run [intentId] directly, as the user picked it (a `/command`): no matching, no chain. Floors and the
     * last-active skill follow the result like any other turn. Null = no such skill or intent.
     */
    suspend fun command(intentId: String, slots: Map<String, Any>, utterance: String, ctx: SkillContext): Turn? {
        val skillId = intentId.substringBefore('.')
        val skill = registry.skill(skillId) ?: return null
        if (skill.intents.none { it.id == intentId }) return null
        pending = null
        val call = Invocation(skillId, intentId, slots, ctx.lang, utterance, Invocation.Source.COMMAND)
        lastCommand = intentId to ctx.clock.millis()
        return run(Route.COMMAND, call, ctx)
    }

    /** Hand the floor to [skillId] without a spoken trigger (e.g. a Headphones session opens a conversation). */
    fun hold(skillId: String, listenMs: Long) {
        if (registry.skill(skillId) != null) { floorHolder = skillId; floorListenMs = listenMs }
    }

    /** Called by the audio loop when nobody spoke during the follow-up window. */
    fun floorTimedOut() {
        floorHolder = null
        pending = null
    }

    private suspend fun run(route: Route, call: Invocation, ctx: SkillContext): Turn {
        if (call.intentId == BuiltinIntents.CANCEL) {
            val target = (floorHolder ?: lastActive)?.let(registry::skill)
            floorHolder = null
            val stopped = target?.cancel(ctx)
            if (stopped != null) return Turn(route, target.manifest.id, call, stopped.copy(floor = Floor.Release))
            // Nothing there to stop: something still running (playback) gets the "stop".
            for (other in registry.skills) {
                if (other === target || !other.active()) continue
                val r = other.cancel(ctx) ?: continue
                return Turn(route, other.manifest.id, call, r.copy(floor = Floor.Release))
            }
        }
        val skill = registry.skill(call.skillId) ?: error("Unknown skill ${call.skillId}")
        return apply(route, skill, call, skill.handle(call, ctx))
    }

    private fun apply(route: Route, skill: Skill, call: Invocation?, result: SkillResult): Turn {
        val id = skill.manifest.id
        if (call?.intentId != BuiltinIntents.CANCEL) lastActive = id
        when (val f = result.floor) {
            is Floor.Hold -> { floorHolder = id; floorListenMs = f.listenMs }
            Floor.Release -> if (floorHolder == id) floorHolder = null
            Floor.Keep -> {}
        }
        return Turn(route, id, call, result)
    }

    private companion object {
        const val MAX_COMMAND_WORDS = 12
        const val LONG = "long-content"
        /** The rule behind each route, when nothing more specific decided. */
        val RULES = mapOf(
            Route.EMPTY to "nothing-said", Route.FAST_PATH to "short-command", Route.FUZZY to "misheard-command",
            Route.FLOOR_INTENT to "floor-own", Route.FLOOR_LOCAL to "aside", Route.FLOOR_CONVERSE to "floor",
            Route.TOOL_CALL to "model", Route.LLM_REPLY to "chain", Route.FALLBACK to "chain",
            Route.ASK to "question", Route.ANSWER to "answer", Route.UNKNOWN to "nobody", Route.COMMAND to "picked",
        )
        /** How long a question waits for its answer. */
        const val ANSWER_MS = 30_000L
        /** How long the last command says something about the next one. */
        const val RECENT_MS = 120_000L
        val YES = setOf(
            "si", "si si", "certo", "ok", "okay", "va bene", "confermo", "esatto", "si certo", "si fallo", "fallo", "si grazie",
            "yes", "yeah", "yep", "sure", "do it", "yes do it", "confirm", "go ahead",
        )
        val NO = setOf("no", "no no", "no grazie", "no aspetta", "aspetta", "non farlo", "no thanks", "nope", "don t", "wait", "no wait")
    }
}
