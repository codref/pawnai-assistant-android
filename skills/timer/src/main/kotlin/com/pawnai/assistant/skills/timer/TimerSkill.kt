package com.pawnai.assistant.skills.timer

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Durations
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.sdk.intent
import java.util.UUID

/** Countdown timers, delegated to the system clock via [TimerService] so they survive reboots. */
class TimerSkill : Skill {
    override val manifest = SkillManifest(
        id = "timer",
        name = mapOf(Lang.IT to "Timer", Lang.EN to "Timer"),
        summary = mapOf(Lang.IT to "impostare un timer", Lang.EN to "set a timer"),
    )

    override val intents = listOf(
        intent("timer.set") {
            description = "Start a countdown timer"
            slot("duration", SlotType.Duration(MAX_SECONDS), "How long the timer runs")
            phrases(
                Lang.IT,
                "(metti|imposta|avvia|fai partire|mettimi|impostami) [un] timer [di|da|per] {duration}",
                "timer [di|da|per] {duration}",
                "(fammi|mi fai) un timer [di|da] {duration}",
                "(avvisami|chiamami|svegliami) (tra|fra) {duration}",
                "un timer di {duration}",
            )
            phrases(
                Lang.EN,
                "(set|start) [a|the] timer (for|of) {duration}",
                "[set|start] [a|an] {duration} timer",
                "timer [for] {duration}",
                "(remind|wake|call|alert) me in {duration}",
            )
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val seconds = call.require<Int>("duration")
        val spoken = Durations.speak(seconds, ctx.lang)
        val service = ctx.services.get<TimerService>()
        val label = if (ctx.lang == Lang.IT) "Timer di $spoken" else "$spoken timer"
        if (service == null || !service.startTimer(seconds, label)) {
            return SkillResult.say(
                if (ctx.lang == Lang.IT) "Non riesco a impostare il timer." else "I couldn't set the timer.",
            )
        }
        val card = Card.Countdown(UUID.randomUUID().toString(), label, seconds, ctx.clock.millis())
        return SkillResult.say(
            if (ctx.lang == Lang.IT) "Timer di $spoken avviato." else "Timer set for $spoken.",
            card,
        )
    }

    companion object {
        const val MAX_SECONDS = 24 * 3600
    }
}
