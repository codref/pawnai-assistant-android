package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.BuiltinIntents
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.SkillResult

/**
 * Picks a tool for utterances the fast path did not understand. Implemented by the on-device LLM
 * (function calling over [com.pawnai.assistant.sdk.ToolSchemas]) or by pawn-server.
 */
fun interface ToolSelector {
    suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Invocation?
}

/** How a turn was resolved: useful for the HUD, logs and latency metrics. */
enum class Route { FLOOR_INTENT, FLOOR_CONVERSE, FAST_PATH, FUZZY, TOOL_CALL, FALLBACK, UNKNOWN, EMPTY }

data class Turn(
    val route: Route,
    val skillId: String?,
    val invocation: Invocation?,
    val result: SkillResult,
)

/**
 * Turn routing, in order:
 * 1. a skill holding the floor (conversation mode) gets its own intents, then [Skill.converse];
 *    a generic "stop" always works and releases the floor;
 * 2. the deterministic fast path over every skill;
 * 3. the [ToolSelector] (LLM), if configured;
 * 4. the fallback skill's [Skill.converse] (e.g. the pawn-server conversation);
 * 5. "I didn't understand".
 *
 * Not thread-safe: the assistant handles one turn at a time.
 */
class Router(
    val registry: SkillRegistry,
    private val selector: ToolSelector? = null,
    private val fallbackSkillId: String? = null,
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
                return apply(Route.FLOOR_CONVERSE, holder, null, holder.converse(utterance, ctx))
            }
        }

        registry.matcher.match(utterance, lang)?.let { m ->
            return run(if (m.fuzzy) Route.FUZZY else Route.FAST_PATH, m.toInvocation(lang, utterance), ctx)
        }

        selector?.select(utterance, lang, registry)?.let { return run(Route.TOOL_CALL, it, ctx) }

        fallbackSkillId?.let(registry::skill)?.let { fb ->
            return apply(Route.FALLBACK, fb, null, fb.converse(utterance, ctx))
        }

        val msg = if (lang == Lang.IT) "Scusa, non ho capito." else "Sorry, I didn't get that."
        return Turn(Route.UNKNOWN, null, null, SkillResult.say(msg))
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
