package com.pawnai.assistant.skills.core

import com.pawnai.assistant.sdk.BuiltinIntents
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.sdk.intent
import java.time.LocalTime

/** Always-on basics: stop/cancel (routed by the brain to the active skill), greetings, help. */
class CoreSkill : Skill {
    override val manifest = SkillManifest(
        id = "core",
        name = mapOf(Lang.IT to "Base", Lang.EN to "Core"),
    )

    override val intents = listOf(
        intent(BuiltinIntents.CANCEL) {
            description = "Stop or cancel whatever the assistant is doing"
            exposeToLlm = false // must be instant and deterministic
            phrases(Lang.IT, "stop", "basta [cosi]", "(annulla|annullare)", "fermati", "ferma [tutto]", "smettila", "lascia (stare|perdere)", "niente", "zitto")
            phrases(Lang.EN, "stop", "cancel", "never mind", "nevermind", "forget it", "be quiet", "nothing")
        },
        intent("core.greeting") {
            description = "The user greets the assistant or asks how it is"
            phrases(Lang.IT, "ciao", "salve", "buongiorno", "buonasera", "buon pomeriggio", "come (stai|va)", "ciao come stai")
            phrases(Lang.EN, "hello", "hi", "hey there", "good (morning|afternoon|evening)", "how are you", "how is it going")
        },
        intent("core.help") {
            description = "The user asks what the assistant can do"
            phrases(Lang.IT, "[che] cosa sai fare", "aiuto", "quali comandi conosci", "cosa puoi fare [per me]")
            phrases(Lang.EN, "what can you do", "help", "what are your skills", "what do you know how to do")
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult = when (call.intentId) {
        BuiltinIntents.CANCEL -> dismissRingingOrOk(ctx)
        "core.greeting" -> SkillResult.say(greeting(ctx))
        "core.help" -> SkillResult.say(help(ctx))
        else -> SkillResult.Silent
    }

    /** Alexa-like: bare "stop"/"basta" silences a ringing timer when nothing else claimed cancel. */
    private suspend fun dismissRingingOrOk(ctx: SkillContext): SkillResult {
        val service = ctx.services.get<TimerService>()
        val ringing = service?.list()?.filter { it.ringing }.orEmpty()
        when {
            ringing.size == 1 -> {
                service?.dismiss(ringing[0].id)
                return SkillResult.say(if (ctx.lang == Lang.IT) "Ok, timer spento." else "Okay, timer silenced.")
            }
            ringing.size > 1 -> return SkillResult.say(
                if (ctx.lang == Lang.IT) "Quale timer vuoi spegnere? ${ringing.joinToString { it.name ?: it.label }}"
                else "Which timer should I silence? ${ringing.joinToString { it.name ?: it.label }}",
            )
        }
        return SkillResult.say(if (ctx.lang == Lang.IT) "Ok." else "Okay.")
    }

    private fun greeting(ctx: SkillContext): String {
        val h = LocalTime.now(ctx.clock).hour
        return when (ctx.lang.canonical) {
            Lang.IT -> when (h) { in 5..12 -> "Buongiorno!"; in 13..17 -> "Ciao! Buon pomeriggio."; else -> "Buonasera!" } + " Dimmi pure."
            else -> when (h) { in 5..11 -> "Good morning!"; in 12..17 -> "Good afternoon!"; else -> "Good evening!" } + " How can I help?"
        }
    }

    private fun help(ctx: SkillContext): String {
        val items = ctx.skills().mapNotNull { it.summary[ctx.lang] }
        if (items.isEmpty()) return if (ctx.lang == Lang.IT) "Per ora so solo chiacchierare." else "For now I can only chat."
        val list = if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") +
            (if (ctx.lang == Lang.IT) " e " else " and ") + items.last()
        return if (ctx.lang == Lang.IT) "Posso $list." else "I can $list."
    }
}
