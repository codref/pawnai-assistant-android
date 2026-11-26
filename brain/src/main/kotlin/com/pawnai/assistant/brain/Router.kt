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
    /** No tool fits; the model answered in words (used only when no fallback skill is configured). */
    data class Reply(val text: String) : Selection
}

/**
 * Picks a tool for utterances the fast path did not understand. Implemented by the on-device LLM
 * (function calling over [com.pawnai.assistant.sdk.ToolSchemas]) or by pawn-server.
 * Null = no opinion (model unavailable, invalid call).
 */
fun interface ToolSelector {
    suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Selection?
}

/** How a turn was resolved: useful for the HUD, logs and latency metrics. */
enum class Route { FLOOR_INTENT, FLOOR_LOCAL, FLOOR_CONVERSE, FAST_PATH, FUZZY, TOOL_CALL, LLM_REPLY, FALLBACK, UNKNOWN, EMPTY }

data class Turn(
    val route: Route,
    val skillId: String?,
    val invocation: Invocation?,
    val result: SkillResult,
)

/**
 * Turn routing, in order:
 * 1. a skill holding the floor (conversation mode) gets its own intents; then an exact (non-fuzzy)
 *    command for another skill runs locally without dropping the floor ("che ore sono" mid-chat);
 *    everything else is [Skill.converse]. A generic "stop" always works and releases the floor;
 * 2. the deterministic fast path over every skill;
 * 3. the [ToolSelector] (LLM), if configured: a tool call runs the skill;
 * 4. the fallback skill's [Skill.converse] (e.g. the pawn-server conversation);
 * 5. the selector's own words, if it answered without a tool;
 * 6. "I didn't understand".
 *
 * Not thread-safe: the assistant handles one turn at a time.
 */
class Router(
    val registry: SkillRegistry,
    private val selector: ToolSelector? = null,
    /** Mutable: the app enables the pawn-server fallback only once the server is configured. */
    var fallbackSkillId: String? = null,
) {
    var floorHolder: String? = null
        private set
    var floorListenMs: Long = 0
        private set
    private var lastActive: String? = null

    suspend fun handle(utterance: String, ctx: SkillContext): Turn {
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
                val local = registry.matcher.match(utterance, lang)?.takeIf { !it.fuzzy }
                if (local != null) return run(Route.FLOOR_LOCAL, local.toInvocation(lang, utterance), ctx)
                return apply(Route.FLOOR_CONVERSE, holder, null, holder.converse(utterance, ctx))
            }
        }

        registry.matcher.match(utterance, lang)?.let { m ->
            return run(if (m.fuzzy) Route.FUZZY else Route.FAST_PATH, m.toInvocation(lang, utterance), ctx)
        }

        val selection = selector?.select(utterance, lang, registry)
        if (selection is Selection.Call) return run(Route.TOOL_CALL, selection.invocation, ctx)

        fallbackSkillId?.let(registry::skill)?.let { fb ->
            return apply(Route.FALLBACK, fb, null, fb.converse(utterance, ctx))
        }

        if (selection is Selection.Reply && selection.text.isNotBlank()) {
            return Turn(Route.LLM_REPLY, null, null, SkillResult.say(selection.text))
        }

        val msg = if (lang == Lang.IT) "Scusa, non ho capito." else "Sorry, I didn't get that."
        return Turn(Route.UNKNOWN, null, null, SkillResult.say(msg))
    }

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
