package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Spoken conversation with the pawn agent (pawn-server). "Parliamo" opens a conversation: the skill
 * holds the floor, so every utterance goes to the server and the assistant keeps listening after
 * each answer (no wake word) until silence, "fine conversazione" or "stop". It is also the router's
 * fallback: anything no local skill or tool handles becomes a turn of the conversation.
 *
 * Access is "chat" only (no server-side tools); full access with a biometric unlock comes later.
 */
class PawnSkill(
    private val clientFactory: (PawnServerSettings) -> PawnServerClient = { PawnServerClient(it.url, it.token) },
    private val newId: () -> String = { "voice:" + UUID.randomUUID() },
) : Skill {
    override val manifest = SkillManifest(
        id = "pawn",
        name = mapOf(Lang.IT to "Pawn", Lang.EN to "Pawn"),
        summary = mapOf(Lang.IT to "parlare con l'agente pawn", Lang.EN to "talk with the pawn agent"),
    )

    var conversation: String? = null
        private set
    private var failures = 0

    override val intents = listOf(
        intent("pawn.start") {
            description = "Start a spoken conversation with the pawn agent"
            exposeToLlm = false
            phrases(
                Lang.IT, "parliamo [un po]", "chiacchieriamo", "voglio parlare [con te|con pawn]",
                "(inizia|iniziamo|avvia|apri|facciamo|cominciamo) [una|la] (conversazione|chiacchierata)",
            )
            phrases(Lang.EN, "let s (talk|chat)", "(start|begin|open|have) [a|the] (conversation|chat)", "i want to talk [to you]")
        },
        intent("pawn.end") {
            description = "End the conversation with the pawn agent"
            exposeToLlm = false
            phrases(
                Lang.IT, "(fine|chiudi|chiudiamo|termina|finiamo|basta) [la|con la] (conversazione|chiacchierata)",
                "abbiamo finito", "ho finito", "ciao ciao", "a dopo", "arrivederci",
            )
            phrases(Lang.EN, "(end|close|stop|finish) [the] (conversation|chat)", "we re done", "that s all", "goodbye", "bye")
        },
        intent("pawn.ask") {
            description = "Ask the pawn agent a question (general knowledge, the user's notes and data)"
            slot("question", SlotType.FreeText(300), "The question, in the user's words")
            phrases(Lang.IT, "chiedi a pawn {question}", "domanda a pawn {question}")
            phrases(Lang.EN, "ask pawn {question}")
        },
    )

    private fun settings(ctx: SkillContext) = ctx.services.get<PawnServerSettings>()?.takeIf { it.configured }

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val it = ctx.lang == Lang.IT
        return when (call.intentId) {
            "pawn.start" -> {
                if (settings(ctx) == null) return notConfigured(ctx)
                conversation = newId(); failures = 0
                SkillResult(Speech.Text(if (it) "Dimmi." else "I'm listening."), floor = Floor.Hold(FOLLOW_UP_MS))
            }
            "pawn.end" -> {
                val was = conversation != null
                conversation = null
                SkillResult(
                    Speech.Text(if (!was) (if (it) "Non stiamo parlando." else "We're not talking.") else if (it) "Ok, a dopo." else "Okay, talk later."),
                    floor = Floor.Release, endSession = was,
                )
            }
            "pawn.ask" -> converse(call.require("question"), ctx)
            else -> SkillResult.Silent
        }
    }

    override suspend fun converse(text: String, ctx: SkillContext): SkillResult {
        val s = settings(ctx) ?: return notConfigured(ctx)
        val it = ctx.lang == Lang.IT
        val conv = conversation ?: newId().also { conversation = it; failures = 0 }
        val answer = try {
            withContext(Dispatchers.IO) { clientFactory(s).voice(conv, text, lang = ctx.lang.code) }
        } catch (e: PawnServerException) {
            failures++
            if (failures >= MAX_FAILURES) {
                conversation = null
                return SkillResult(
                    Speech.Text(if (it) "Pawn non risponde. Chiudo la conversazione." else "Pawn isn't answering. Closing the conversation."),
                    floor = Floor.Release, endSession = true,
                )
            }
            return SkillResult(
                Speech.Text(if (it) "Non riesco a raggiungere pawn, riprova." else "I can't reach pawn, try again."),
                floor = Floor.Hold(FOLLOW_UP_MS),
            )
        }
        failures = 0
        val ends = "end" in answer.controls
        if (ends) conversation = null
        return SkillResult(
            Speech.Text(answer.text.ifBlank { if (it) "Non ho una risposta." else "I have no answer." }),
            floor = if (ends) Floor.Release else Floor.Hold(FOLLOW_UP_MS),
            endSession = ends,
        )
    }

    override suspend fun cancel(ctx: SkillContext): SkillResult? {
        if (conversation == null) return null
        conversation = null
        return SkillResult.say(if (ctx.lang == Lang.IT) "Ok, chiudo la conversazione." else "Okay, closing the conversation.")
            .copy(floor = Floor.Release, endSession = true)
    }

    private fun notConfigured(ctx: SkillContext) = SkillResult.say(
        if (ctx.lang == Lang.IT) "Il server di pawn non è configurato." else "The pawn server is not configured.",
    ).copy(floor = Floor.Release)

    companion object {
        const val FOLLOW_UP_MS = 8000L
        const val MAX_FAILURES = 3
    }
}
