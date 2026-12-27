package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.FastMatch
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

/**
 * Quick notes and reminders: "nota: chiama Anna", "annota comprare il latte", "ricordami domani alle 9
 * di …" ([NoteParser]). The words go straight to pawn-server `POST /v1/assistants/drops`, which also
 * works out the time, and the skill says what was saved. No model turn and no tools, so it works in
 * locked access; it never opens or extends a conversation (the floor stays as it was).
 * Spec: pawnai docs/plans/QUICK_DROP.md.
 */
class NoteSkill(
    private val clientFactory: (PawnServerSettings) -> PawnServerClient = { PawnServerClient(it.url, it.token) },
) : Skill {
    override val manifest = SkillManifest(
        id = "note",
        name = mapOf(Lang.IT to "Note e promemoria", Lang.EN to "Notes and reminders"),
        summary = mapOf(Lang.IT to "annotare al volo e ricordarti le cose", Lang.EN to "drop a quick note and remind you of things"),
        cues = mapOf(
            Lang.IT to listOf("ricordami", "ricordamelo", "promemoria"),
            Lang.EN to listOf("remind me", "reminder"),
        ),
    )

    override val intents = listOf(
        intent("note.drop") {
            description = "Save a quick note as dictated, after 'nota:' / 'annota' / 'note:' / 'drop:'"
            exposeToLlm = false
            phrase = false
            slot("text", SlotType.FreeText(MAX_LENGTH), "The note, as dictated")
            slot("when", SlotType.FreeText(MAX_WHEN), "Time phrase in the note, as said", required = false)
            // The matching is in rawMatch; this keeps the intent reachable by its canonical form.
            raw(Lang.IT, COLON)
            raw(Lang.EN, COLON)
        },
        intent("note.remind") {
            description = "The user asks to be reminded of something to do, maybe at a time. Not a plain countdown (timer.set)"
            phrase = false
            slot("text", SlotType.FreeText(MAX_LENGTH), "What to remind, without the time phrase",
                ask = "Cosa devo ricordarti?" to "What should I remind you of?")
            slot("when", SlotType.FreeText(MAX_WHEN), "The time phrase as said ('domani alle 9'), empty if none", required = false)
            examples("ricordami di chiamare Anna domani alle 9", "remind me tomorrow at 9 to send the invoice")
        },
    )

    override fun rawMatch(utterance: String, lang: Lang): FastMatch? {
        NoteParser.reminder(utterance)?.let { r ->
            return FastMatch("note.remind", buildMap { put("text", r.text); r.whenSaid?.let { put("when", it) } })
        }
        return NoteParser.drop(utterance)?.let { n ->
            FastMatch("note.drop", buildMap { put("text", n.text); n.whenSaid?.let { put("when", it) } }, weak = n.loose)
        }
    }

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult = when (call.intentId) {
        "note.drop" -> save(call.require("text"), call.slot<String>("when"), ctx)
        "note.remind" -> {
            // A model's slots can still carry the head; the words as heard beat them.
            val heard = NoteParser.reminder(call.utterance)
            val text = heard?.text ?: NoteParser.stripReminderHead(call.require("text"))
            // Always send a time ("" = none said): that makes it a reminder, and the server picks one.
            save(text, heard?.whenSaid ?: call.slot<String>("when").orEmpty(), ctx)
        }
        else -> SkillResult.Silent
    }

    /** [whenSaid] null = a plain note. */
    private suspend fun save(text: String, whenSaid: String?, ctx: SkillContext): SkillResult {
        val it = ctx.lang.canonical == Lang.IT
        // Show what was heard: the user may want to check it.
        val title = if (whenSaid == null) (if (it) "Nota" else "Note") else (if (it) "Promemoria" else "Reminder")
        val card = Card.Message(title, text)
        val s = ctx.services.get<PawnServerSettings>()?.takeIf { s -> s.configured }
            ?: return SkillResult(
                Speech.Text(if (it) "Il server di pawn non è configurato." else "The pawn server is not configured."),
                card = card,
            )
        val receipt = try {
            withContext(Dispatchers.IO) { clientFactory(s).drop(text, s.deviceId.ifBlank { null }, ctx.lang.code, whenSaid) }
        } catch (e: PawnServerException) {
            val line = when (e.code) {
                401 -> if (it) "Il server ha rifiutato la nota." else "The server refused the note."
                else -> if (it) "Non riesco a salvare la nota." else "I couldn't save the note."
            }
            return SkillResult(Speech.Text(line), card = card, floor = Floor.Keep)
        }
        return SkillResult(Speech.Text(ack(receipt, text, whenSaid, it)), card = card, floor = Floor.Keep)
    }

    /** The note read back, or the reminder's time. */
    private fun ack(receipt: DropReceipt, text: String, whenSaid: String?, it: Boolean): String {
        val said = NoteParser.readback(text)
        if (whenSaid != null) {
            if (receipt.remindAt != null || receipt.duplicate) return receipt.speak.ifBlank { if (it) "Promemoria impostato." else "Reminder set." }
            // Saved, but with no reminder (an older server): say so, or the user waits for nothing.
            return if (it) "Annotato: $said. Ma il server non ha impostato il promemoria."
            else "Noted: $said. But the server didn't set the reminder."
        }
        val ack = receipt.speak.ifBlank { if (it) "Annotato." else "Noted." }.trimEnd(' ', '.', '!')
        return if (said.isEmpty()) "$ack." else "$ack: $said."
    }

    companion object {
        const val MAX_LENGTH = 2000
        private const val MAX_WHEN = 120
        private val COLON = Regex("^\\s*(?:nota|note|drop)\\s*:\\s*(?<text>\\S.*?)\\s*$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}
