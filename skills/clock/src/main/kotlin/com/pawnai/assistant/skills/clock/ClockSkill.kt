package com.pawnai.assistant.skills.clock

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.intent
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class ClockSkill : Skill {
    override val manifest = SkillManifest(
        id = "clock",
        name = mapOf(Lang.IT to "Orologio", Lang.EN to "Clock"),
        summary = mapOf(Lang.IT to "dirti l'ora e la data", Lang.EN to "tell you the time and date"),
        cues = mapOf(
            Lang.IT to listOf("che ore", "che ora", "orario", "che giorno", "che data", "data di oggi"),
            Lang.EN to listOf("what time", "the time", "what day", "the date", "todays date"),
        ),
    )

    override val intents = listOf(
        intent("clock.time") {
            description = "Tell the current time"
            phrases(
                Lang.IT, "che (ore sono|ora e)", "[sai|mi dici] che ore sono", "(dimmi|mi dici) l ora", "l ora",
                "che ora (abbiamo|fa)",
            )
            phrases(
                Lang.EN, "(what s|whats|what is) the time [now]", "what time is it [now]", "do you know what time it is",
                "(tell me|give me) the time", "the time", "time",
            )
        },
        intent("clock.date") {
            description = "Tell today's date and weekday"
            phrases(
                Lang.IT, "[oggi] che (giorno|data) e [oggi]", "quanti ne abbiamo [oggi]", "(dimmi|mi dici) la data [di oggi]",
                "che giorno (abbiamo|siamo) [oggi]", "la data [di oggi]",
            )
            phrases(
                Lang.EN, "what day is (it|today) [today]", "(what s|whats|what is) (the date|today s date|todays date) [today]",
                "(tell me|give me) the date", "the date", "what is today",
            )
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult = when (call.intentId) {
        "clock.time" -> SkillResult.say(speakTime(LocalTime.now(ctx.clock), ctx.lang))
        "clock.date" -> SkillResult.say(speakDate(LocalDate.now(ctx.clock), ctx.lang))
        else -> SkillResult.Silent
    }

    companion object {
        fun speakTime(t: LocalTime, lang: Lang): String = when (lang.canonical) {
            Lang.IT -> {
                val m = t.minute
                val tail = if (m == 0) "" else " e $m"
                when {
                    t.hour == 0 && m == 0 -> "È mezzanotte."
                    t.hour == 12 && m == 0 -> "È mezzogiorno."
                    t.hour == 1 -> "È l'una$tail."
                    else -> "Sono le ${t.hour}$tail."
                }
            }
            else -> {
                val h12 = (t.hour + 11) % 12 + 1
                val ampm = if (t.hour < 12) "AM" else "PM"
                if (t.minute == 0) "It's $h12 $ampm." else "It's $h12:${"%02d".format(t.minute)} $ampm."
            }
        }

        fun speakDate(d: LocalDate, lang: Lang): String = when (lang.canonical) {
            Lang.IT -> "Oggi è " + d.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ITALIAN)) + "."
            else -> "Today is " + d.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH)) + "."
        }
    }
}
