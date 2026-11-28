package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Card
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
 * Access starts as "chat" (no server-side tools). "Sblocca le sessioni" asks the phone to verify the
 * user (fingerprint, face or screen lock, see [PawnAccess]); while unlocked, turns go out as "full".
 * Access locks again on "blocca le sessioni", when the server sends the lock control, when the
 * conversation ends, or when the unlock expires. "Sblocca col telefono" (said to the laptop in the
 * Linux client) means the same thing here: this is the phone.
 *
 * "Continua qui" takes over the conversation the laptop (or another assistant) was having in the last
 * few minutes (pawn-server `/v1/pawn/voice/active` + `claim`, pawnai docs/VOICE_PROTOCOL.md). Turns
 * carry this phone's device id once the phone bridge is registered.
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
        intent("pawn.unlock") {
            description = "Unlock full access (sessions, notes, tools) of the pawn agent"
            exposeToLlm = false
            phrases(
                Lang.IT, "sblocca [le|la|i|gli] [sessioni|sessione|accesso [completo]|strumenti|tutto]",
                "(attiva|dammi|voglio) [l] accesso completo",
            )
            phrases(Lang.EN, "unlock [the] [sessions|session|full access|access|tools]", "(give me|enable) full access")
        },
        intent("pawn.lock") {
            description = "Lock the pawn agent back to chat only"
            exposeToLlm = false
            phrases(
                Lang.IT, "(blocca|richiudi|riblocca|revoca|togli) [le|la|i|gli|l] (sessioni|sessione|accesso [completo]|strumenti|pawn|tutto)",
                "(blocca|richiudi) [l] accesso",
            )
            phrases(Lang.EN, "lock [the] (sessions|session|full access|access|tools|pawn)", "revoke [full] access")
        },
        intent("pawn.unlock_phone") {
            description = "Unlock full access by confirming on the phone"
            exposeToLlm = false
            phrases(Lang.IT, "sblocca (col|con il|dal|sul) telefono", "sblocca (col|con il|dal) cellulare")
            phrases(Lang.EN, "unlock (with|from|on) [the|my] phone")
        },
        intent("pawn.resume") {
            description = "Continue here the conversation started on another device"
            exposeToLlm = false
            phrases(
                Lang.IT, "(continua|continuiamo|riprendi|riprendiamo|prosegui|proseguiamo) (qui|qua|la conversazione|il discorso|da qui)",
            )
            phrases(Lang.EN, "(continue|resume) (here|the conversation)", "pick up where we left off")
        },
        intent("pawn.ask") {
            description = "Ask the pawn agent a question (general knowledge, the user's notes and data)"
            slot("question", SlotType.FreeText(300), "The question, in the user's words")
            phrases(Lang.IT, "chiedi a pawn {question}", "domanda a pawn {question}")
            phrases(Lang.EN, "ask pawn {question}")
        },
    )

    /** Forget the current conversation: the next turn starts a new one on the server. */
    fun reset() { conversation = null; failures = 0; relockOnReset?.invoke() }
    /** Set by the app: closing the conversation also closes full access. */
    var relockOnReset: (() -> Unit)? = null

    private fun access(ctx: SkillContext) = ctx.services.get<PawnAccess>()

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
                reset()
                SkillResult(
                    Speech.Text(if (!was) (if (it) "Non stiamo parlando." else "We're not talking.") else if (it) "Ok, a dopo." else "Okay, talk later."),
                    floor = Floor.Release, endSession = was,
                )
            }
            "pawn.resume" -> resume(ctx)
            "pawn.unlock", "pawn.unlock_phone" -> {
                if (settings(ctx) == null) return notConfigured(ctx)
                val a = access(ctx) ?: return SkillResult.say(if (it) "Lo sblocco non è disponibile qui." else "Unlocking isn't available here.")
                if (conversation == null) { conversation = newId(); failures = 0 } // unlocking implies talking
                if (a.unlocked) return SkillResult(Speech.Text(if (it) "È già sbloccato." else "It's already unlocked."), floor = Floor.Hold(FOLLOW_UP_MS))
                a.requestUnlock()
                // Give the user time to reach the phone; the app announces the result.
                SkillResult(Speech.Text(if (it) "Conferma sul telefono." else "Confirm on the phone."), floor = Floor.Hold(UNLOCK_WAIT_MS))
            }
            "pawn.lock" -> {
                val a = access(ctx)
                if (a == null || !a.unlocked) return SkillResult(Speech.Text(if (it) "È già bloccato." else "It's already locked."), floor = Floor.Keep)
                a.lock()
                SkillResult(Speech.Text(if (it) "Accesso completo bloccato." else "Full access locked."), floor = Floor.Keep)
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
            val level = if (access(ctx)?.unlocked == true) "full" else "chat"
            withContext(Dispatchers.IO) {
                clientFactory(s).voice(conv, text, access = level, lang = ctx.lang.code, deviceId = s.deviceId.ifBlank { null })
            }
        } catch (e: PawnServerException) {
            failures++
            if (failures >= MAX_FAILURES) {
                reset()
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
        if ("lock" in answer.controls) access(ctx)?.lock()
        val ends = "end" in answer.controls
        if (ends) { reset(); System.err.println("pawn: server ended the conversation (controls=${answer.controls})") }
        val (speech, display) = voiceFirst(answer, it)
        return SkillResult(
            Speech.Text(speech),
            card = display?.let { Card.Message("Pawn", it) },
            floor = if (ends) Floor.Release else Floor.Hold(FOLLOW_UP_MS),
            endSession = ends,
        )
    }

    /** "Continua qui": claim the newest conversation another assistant holds and keep the floor. */
    private suspend fun resume(ctx: SkillContext): SkillResult {
        val s = settings(ctx) ?: return notConfigured(ctx)
        val it = ctx.lang == Lang.IT
        val device = s.deviceId.ifBlank { null }
        val thread = (try {
            withContext(Dispatchers.IO) {
                val client = clientFactory(s)
                val found = client.activeThread(excludeDevice = device) ?: return@withContext null
                if (device != null) client.claim(found.conversation, device).let { c -> c.copy(lastAnswer = c.lastAnswer ?: found.lastAnswer, fromDevice = c.fromDevice ?: found.deviceName) }
                else found.copy(fromDevice = found.deviceName)
            }
        } catch (e: PawnServerException) {
            return SkillResult.say(if (it) "Non riesco a riprendere quella conversazione." else "I can't pick that conversation up.")
        }) ?: return SkillResult.say(if (it) "Non c'è una conversazione da riprendere." else "There's no conversation to pick up.")
        access(ctx)?.lock() // access never travels with a conversation
        conversation = thread.conversation; failures = 0
        val from = thread.fromDevice?.let { d -> if (it) " da $d" else " from $d" }.orEmpty()
        val last = firstSentence(thread.lastAnswer.orEmpty())
        val head = if (it) "Riprendo$from." else "Picking up$from."
        val speech = if (last.isEmpty()) head else "$head ${if (it) "Ero rimasto a:" else "Last thing I said:"} $last"
        return SkillResult(
            Speech.Text(speech),
            card = thread.lastAnswer?.takeIf { a -> a.isNotBlank() }?.let { a -> Card.Message("Pawn", a) },
            floor = Floor.Hold(FOLLOW_UP_MS),
        )
    }

    private fun firstSentence(text: String, limit: Int = 160): String {
        val flat = text.split(Regex("\\s+")).filter { w -> w.isNotEmpty() }.joinToString(" ")
        val m = Regex("^(.+?[.!?])(\\s|$)").find(flat)
        val out = m?.groupValues?.get(1) ?: flat
        return if (out.length <= limit) out else out.take(limit - 1).trimEnd() + "…"
    }

    /**
     * Voice comes first: speak only what is meant to be spoken, and send detail to the screen.
     * An older server may still return the agent's `[tool] …` trail as the answer: never read that
     * aloud; show it and say where it is.
     */
    private fun voiceFirst(a: VoiceAnswer, it: Boolean): Pair<String, String?> {
        val text = a.text.trim()
        if (text.startsWith("[tool]")) {
            val shown = text.lines().joinToString("\n") { l -> l.removePrefix("[tool] ").let { x -> "- $x" } }
            return (if (it) "Ho trovato dei risultati, ma non una risposta da leggere: li vedi sullo schermo."
            else "I found results but no answer to read: they're on the screen.") to listOfNotNull(a.display, shown).joinToString("\n\n")
        }
        return text.ifBlank { if (it) "Non ho una risposta." else "I have no answer." } to a.display
    }

    override suspend fun cancel(ctx: SkillContext): SkillResult? {
        if (conversation == null) return null
        reset()
        return SkillResult.say(if (ctx.lang == Lang.IT) "Ok, chiudo la conversazione." else "Okay, closing the conversation.")
            .copy(floor = Floor.Release, endSession = true)
    }

    private fun notConfigured(ctx: SkillContext) = SkillResult.say(
        if (ctx.lang == Lang.IT) "Il server di pawn non è configurato." else "The pawn server is not configured.",
    ).copy(floor = Floor.Release)

    companion object {
        const val FOLLOW_UP_MS = 8000L
        const val MAX_FAILURES = 3
        const val UNLOCK_WAIT_MS = 30_000L
    }
}
