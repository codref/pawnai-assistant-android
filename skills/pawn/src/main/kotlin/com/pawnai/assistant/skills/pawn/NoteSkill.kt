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

/**
 * Quick drops: "nota: chiama Anna", "note, buy milk", "drop: …" (also appunta, annota, segna; the
 * colon or comma is required, so "note che cosa hai detto" is not one). The text goes straight to
 * pawn-server `POST /v1/assistants/drops` and the skill says the server's `speak` ("Annotato." /
 * "Già annotato."). No model turn and no tools, so it works in locked access; it never opens or
 * extends a conversation (the floor stays as it was). Spec: pawnai docs/plans/QUICK_DROP.md.
 *
 * Matched on the raw utterance ([com.pawnai.assistant.sdk.IntentSpec.raw]): normalising would erase
 * the colon. The note text is kept as heard; a leading `!task` is handled by the server.
 */
class NoteSkill(
    private val clientFactory: (PawnServerSettings) -> PawnServerClient = { PawnServerClient(it.url, it.token) },
) : Skill {
    override val manifest = SkillManifest(
        id = "note",
        name = mapOf(Lang.IT to "Note veloci", Lang.EN to "Quick notes"),
        summary = mapOf(Lang.IT to "annotare al volo su pawn", Lang.EN to "drop a quick note into pawn"),
    )

    override val intents = listOf(
        intent("note.drop") {
            description = "Save a quick note as dictated, after 'nota:' / 'note:' / 'drop:'"
            exposeToLlm = false
            phrase = false
            slot("text", SlotType.FreeText(MAX_LENGTH), "The note, as dictated")
            raw(Lang.IT, DROP_RE)
            raw(Lang.EN, DROP_RE)
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult = when (call.intentId) {
        "note.drop" -> drop(call.require("text"), ctx)
        else -> SkillResult.Silent
    }

    private suspend fun drop(text: String, ctx: SkillContext): SkillResult {
        val it = ctx.lang == Lang.IT
        // Show what was heard: the user may want to check it.
        val card = Card.Message(if (it) "Nota" else "Note", text)
        val s = ctx.services.get<PawnServerSettings>()?.takeIf { s -> s.configured }
            ?: return SkillResult(
                Speech.Text(if (it) "Il server di pawn non è configurato." else "The pawn server is not configured."),
                card = card,
            )
        val receipt = try {
            withContext(Dispatchers.IO) { clientFactory(s).drop(text, s.deviceId.ifBlank { null }, ctx.lang.code) }
        } catch (e: PawnServerException) {
            val line = when (e.code) {
                401 -> if (it) "Il server ha rifiutato la nota." else "The server refused the note."
                else -> if (it) "Non riesco a salvare la nota." else "I couldn't save the note."
            }
            return SkillResult(Speech.Text(line), card = card, floor = Floor.Keep)
        }
        val speak = receipt.speak.ifBlank { if (it) "Annotato." else "Noted." }
        return SkillResult(Speech.Text(speak), card = card, floor = Floor.Keep)
    }

    companion object {
        const val MAX_LENGTH = 2000

        /** A prefix (after optional "ok pawn"), then a required colon or comma, then the note. */
        val DROP_RE = Regex(
            "^\\s*(?:(?:ok|okay|ehi|hey|pawn)\\b[\\s,.!]*)*(?:nota|note|drop|appunta|annota|segna)\\s*[:,]\\s*(?<text>\\S.*?)\\s*$",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
    }
}
