package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.BuiltinIntents
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.SkillResult

/** What a [ToolSelector] decided for an utterance. */
sealed interface Selection {
    /** A validated tool call (see [com.pawnai.assistant.sdk.ToolSchemas.decode]). */
    data class Call(val invocation: Invocation) : Selection
    /** No tool fits; the model answered in words. */
    data class Reply(val text: String) : Selection
    /** Nothing usable, and why ("unknown", "timer.set: missing duration"). */
    data class None(val why: String) : Selection
}

/**
 * Picks a tool for utterances the fast path did not understand. Implemented by the on-device LLM
 * (function calling over [com.pawnai.assistant.sdk.ToolSchemas]).
 * Null = no opinion and no reason to give; prefer [Selection.None].
 */
fun interface ToolSelector {
    suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Selection?
}

/** What one backend of the reply chain made of an utterance. */
sealed interface Reply {
    /** Run a local skill (the on-device LLM picked a tool). */
    data class Call(val invocation: Invocation) : Reply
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
    /** Why this backend cannot answer now, or null. Must be cheap (no network). */
    fun unavailable(ctx: SkillContext): String? = null
    suspend fun reply(utterance: String, ctx: SkillContext, registry: SkillRegistry): Reply
}

/** The on-device LLM: a tool call runs a local skill, otherwise its own words. */
class SelectorBackend(
    override val id: String,
    private val selector: ToolSelector,
    private val availability: (SkillContext) -> String? = { null },
) : ReplyBackend {
    override fun unavailable(ctx: SkillContext) = availability(ctx)
    override suspend fun reply(utterance: String, ctx: SkillContext, registry: SkillRegistry): Reply =
        when (val s = selector.select(utterance, ctx.lang, registry)) {
            is Selection.Call -> Reply.Call(s.invocation)
            is Selection.Reply -> if (s.text.isBlank()) Reply.Declined() else Reply.Words(s.text)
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
    override suspend fun reply(utterance: String, ctx: SkillContext, registry: SkillRegistry): Reply {
        val skill = registry.skill(skillId) ?: return Reply.Declined()
        return skill.tryConverse(utterance, ctx)?.let { Reply.Converse(skillId, it) } ?: Reply.Declined()
    }
}

/** How a turn was resolved: useful for the HUD, logs and latency metrics. */
enum class Route { FLOOR_INTENT, FLOOR_LOCAL, FLOOR_CONVERSE, FAST_PATH, FUZZY, TOOL_CALL, LLM_REPLY, FALLBACK, UNKNOWN, EMPTY }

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
 * Local first: when a conversational backend (pawn-server) would get an utterance that mentions a
 * local skill's [com.pawnai.assistant.sdk.SkillManifest.cues] ("mi fai partire un timer da dieci
 * minuti"), the chain's tool selectors (the phone's LLM) are asked first, and only a call into a
 * local skill counts. Otherwise the words go to the conversation as before.
 *
 * Not thread-safe: the assistant handles one turn at a time.
 */
class Router(
    val registry: SkillRegistry,
    /** Mutable: the app rebuilds it when the Brain settings change. */
    var chain: List<ReplyBackend> = emptyList(),
) {
    var floorHolder: String? = null
        private set
    var floorListenMs: Long = 0
        private set
    private var lastActive: String? = null

    suspend fun handle(utterance: String, ctx: SkillContext): Turn {
        asked.clear()
        tried.clear()
        return route(utterance, ctx).copy(localFirst = tried.toList())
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
                localFirst(utterance, ctx, holderId)?.let { return it }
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
        firstUp?.skillId?.let { conv -> localFirst(utterance, ctx, conv)?.let { return it } }
        chain(utterance, ctx, exclude = null, skipped)?.let { return it }

        val msg = if (lang == Lang.IT) "Scusa, non ho capito." else "Sorry, I didn't get that."
        return Turn(Route.UNKNOWN, null, null, SkillResult.say(msg), skipped = skipped)
    }

    /**
     * The local-first pass (see the class doc): ask the chain's tool selectors about a cued utterance
     * before [conversational] gets it. Only a call into a local skill runs now; any other reply is kept
     * in [asked], so if the chain reaches that backend later it answers without a second model run.
     */
    private suspend fun localFirst(utterance: String, ctx: SkillContext, conversational: String): Turn? {
        val cue = registry.cuedSkill(utterance, ctx.lang, exclude = remoteSkills + conversational)
        tried += "cue: ${cue ?: "none"}"
        if (cue == null) return null
        for (backend in chain) {
            if (backend.skillId != null) continue
            backend.unavailable(ctx)?.let { why -> tried += "${backend.id}: $why"; continue }
            val reply = backend.reply(utterance, ctx, registry)
            val call = (reply as? Reply.Call)?.invocation
            if (call != null && call.skillId !in remoteSkills && call.skillId != conversational && registry.skill(call.skillId) != null) {
                return run(Route.TOOL_CALL, call, ctx).copy(backend = backend.id)
            }
            asked[backend.id] = reply
            tried += "${backend.id}: " + when (reply) {
                is Reply.Call -> "picked ${reply.invocation.intentId}"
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
            val reply = asked[backend.id] ?: backend.reply(utterance, ctx, registry)
            var why = "declined"
            val turn = when (reply) {
                is Reply.Call -> {
                    // A tool call into a remote skill (Gemma's "ask pawn") only counts while that
                    // skill's backend is enabled and up; otherwise this backend declined.
                    val target = reply.invocation.skillId
                    val via = chain.firstOrNull { it.skillId == target }
                    val blocked = target == exclude || registry.skill(target) == null ||
                        (target in remoteSkills && (via == null || via !in usable || via.unavailable(ctx) != null))
                    if (blocked) { why = "picked ${reply.invocation.intentId}, not available"; null } else run(Route.TOOL_CALL, reply.invocation, ctx)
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

    /** Hand the floor to [skillId] without a spoken trigger (e.g. a Headphones session opens a conversation). */
    fun hold(skillId: String, listenMs: Long) {
        if (registry.skill(skillId) != null) { floorHolder = skillId; floorListenMs = listenMs }
    }

    /** Called by the audio loop when nobody spoke during the follow-up window. */
    fun floorTimedOut() {
        floorHolder = null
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
}
