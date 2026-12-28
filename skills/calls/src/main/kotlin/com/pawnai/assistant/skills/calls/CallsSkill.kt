package com.pawnai.assistant.skills.calls

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.intent
import com.pawnai.assistant.sdk.t
import java.io.IOException
import java.time.ZonedDateTime

/** "Che riunioni ho oggi?" and "preparami per la prossima call", as the Linux assistant's `calls` command. */
class CallsSkill(private val desk: CallDesk? = null) : Skill {
    override val manifest = SkillManifest(
        id = "calls",
        name = mapOf(Lang.IT to "Riunioni", Lang.EN to "Calls"),
        summary = mapOf(Lang.IT to "prepararti alle riunioni", Lang.EN to "brief you before a call"),
        cues = mapOf(Lang.IT to listOf("riunioni", "prossima call", "prossima riunione"), Lang.EN to listOf("meetings", "next call", "next meeting")),
    )

    override val intents = listOf(
        intent("calls.today") {
            description = "The user asks which meetings or calls are planned today"
            phrase = false // names and times must be said as written
            phrases(
                Lang.IT, "(che|quali|quante) (riunioni|call|meeting) ho [oggi]", "ho [altre] (riunioni|call|meeting) oggi",
                "[dimmi] le [mie] (riunioni|call) di oggi",
            )
            phrases(
                Lang.EN, "(what|which) (meetings|calls) do i have [today]", "do i have [any] [more] (meetings|calls) today",
                "how many (meetings|calls) do i have today",
            )
        },
        intent("calls.prep") {
            description = "The user wants to be prepared or briefed for the next meeting or call"
            phrase = false
            phrases(
                Lang.IT, "preparami (per la|alla) [prossima] (call|riunione|chiamata)", "(quando|a che ora) e la [mia] prossima (call|riunione)",
                "quand'e la [mia] prossima (call|riunione)", "[qual e] la [mia] prossima (call|riunione)",
            )
            phrases(
                Lang.EN, "(brief|prepare|prep) me for (the|my) [next] (call|meeting)", "(when|what) is (the|my) next (call|meeting)",
                "(when's|what's) (the|my) next (call|meeting)",
            )
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val desk = ctx.services.get<CallDesk>() ?: desk
        if (desk == null || !desk.configured) return SkillResult.say(ctx.t("Per il calendario mi serve pawn-server.", "I need pawn-server for the calendar."))
        val now = ZonedDateTime.now(ctx.clock)
        val rows = try {
            desk.upcoming(now.toLocalDate()).filter { it.over > now }
        } catch (_: IOException) {
            return SkillResult.say(ctx.t("Non riesco a leggere il calendario.", "I can't read the calendar."))
        }
        return SkillResult.say(if (call.intentId == "calls.today") today(rows, now, ctx) else prepare(rows, now, desk, ctx))
    }

    private fun today(rows: List<CallBrief>, now: ZonedDateTime, ctx: SkillContext): String {
        val left = rows.filter { it.start.toLocalDate() <= now.toLocalDate() }
        if (left.isEmpty()) return ctx.t("Oggi non hai altre riunioni.", "You have no more meetings today.")
        val listed = left.joinToString(", ") { ctx.t("alle ${clock(it.start)} ${it.title}", "${it.title} at ${clock(it.start)}") }
        return if (left.size == 1) ctx.t("Oggi hai una riunione: $listed.", "You have one meeting today: $listed.")
        else ctx.t("Oggi hai ${left.size} riunioni: $listed.", "You have ${left.size} meetings today: $listed.")
    }

    private fun prepare(rows: List<CallBrief>, now: ZonedDateTime, desk: CallDesk, ctx: SkillContext): String {
        val brief = rows.firstOrNull { it.start >= now } ?: rows.firstOrNull()
            ?: return ctx.t("Non vedo riunioni fino a domani.", "I see no meetings until tomorrow.")
        desk.show(brief)
        val today = brief.start.toLocalDate() == now.toLocalDate()
        val who = brief.people(ctx.lang)
        val head = ctx.t(
            brief.title + ", " + (if (today) "" else "domani ") + "alle ${clock(brief.start)}" + (if (who.isEmpty()) "" else ", con $who") + ". ",
            brief.title + ", " + (if (today) "" else "tomorrow ") + "at ${clock(brief.start)}" + (if (who.isEmpty()) "" else ", with $who") + ". ",
        )
        if (brief.prep.isNotBlank()) return head + ctx.t("La preparazione è sullo schermo.", "The prep is on screen.")
        desk.prepare(brief)
        return head + ctx.t("Preparo gli appunti e li metto sullo schermo.", "I'm writing the prep, it will be on screen.")
    }

    private fun clock(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)
}
