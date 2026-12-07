package com.pawnai.assistant.skills.recording

import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.RecorderControl
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.sdk.RecorderException.Reason
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.intent
import kotlin.math.roundToInt

/**
 * Session recording by voice: start (optionally named), stop, flush, notes, status. A port of the
 * Linux assistant's `recorder` command with the same intent ids and fast-path rules.
 *
 * Notes: the quick drop "nota: …" (note.drop, matched on the raw text) always wins. While a take
 * runs, "aggiungi una nota …" / "prendi nota …" / "annota …" become notes in the recording.
 */
class RecordingSkill(
    /** The app's recorder; also reachable as a [RecorderControl] service (tests). Needed by [active]. */
    private val recorder: RecorderControl? = null,
) : Skill {
    override val manifest = SkillManifest(
        id = "recording",
        name = mapOf(Lang.IT to "Registratore", Lang.EN to "Recorder"),
        summary = mapOf(Lang.IT to "registrare le riunioni", Lang.EN to "record meetings"),
        cues = mapOf(Lang.IT to listOf("registra*"), Lang.EN to listOf("recording")),
    )

    override val intents = listOf(
        intent("recording.start") {
            description = "The user wants to start recording the meeting (session name if said)"
            slot("name", SlotType.FreeText(), "Session name, e.g. standup", required = false)
            phrases(Lang.IT, "inizia a registrare", "(inizia|avvia|fai partire) la registrazione", "registra la (riunione|sessione)", "registra")
            phrases(Lang.EN, "start recording", "record the (meeting|session)", "start a recording")
        },
        intent("recording.stop") {
            description = "The user wants to stop the recording"
            phrases(Lang.IT, "(ferma|termina|chiudi) la registrazione", "stop [alla] registrazione", "smetti di registrare", "basta registrare")
            phrases(Lang.EN, "stop [the] recording", "end the recording")
        },
        intent("recording.flush") {
            description = "The user wants to upload the recording so far, without stopping"
            phrases(Lang.IT, "salva la registrazione", "invia il blocco registrato", "carica quello che hai registrato")
            phrases(Lang.EN, "flush the recording", "save the recording so far", "upload the recording so far")
        },
        intent("recording.note") {
            description = "The user dictates a note for the recording"
            slot("text", SlotType.FreeText(maxLength = 500), "The note text")
            phrase = false
        },
        intent("recording.status") {
            description = "The user asks if a recording is running"
            phrases(Lang.IT, "stai registrando", "da quanto stai registrando", "sei in registrazione")
            phrases(Lang.EN, "are you recording", "how long have you been recording")
        },
    )

    override fun fastMatch(text: String, lang: Lang): FastMatch? {
        if (active()) {
            NOTE_RE.matchEntire(text)?.groups?.get("text")?.value?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { return FastMatch("recording.note", mapOf("text" to it)) }
        }
        START_AS_RE.matchEntire(text)?.groups?.get("name")?.value?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { return FastMatch("recording.start", mapOf("name" to it)) }
        return null
    }

    override fun active(): Boolean = recorder?.status?.value?.recording == true

    private fun recorder(ctx: SkillContext) = ctx.services.get<RecorderControl>() ?: recorder

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val rec = recorder(ctx) ?: return SkillResult.say(ctx.t("Qui non posso registrare.", "I can't record here."))
        return try {
            SkillResult.say(run(call, ctx, rec))
        } catch (e: RecorderException) {
            SkillResult.say(fail(call.intentId, e, ctx))
        }
    }

    private suspend fun run(call: Invocation, ctx: SkillContext, rec: RecorderControl): String = when (call.intentId) {
        "recording.start" -> {
            val name = call.slot<String>("name")?.trim()?.takeIf { it.isNotEmpty() }
            val st = rec.start(name)
            if (name != null) ctx.t("Registrazione avviata in ${st.label}.", "Recording started in ${st.label}.")
            else ctx.t("Registrazione avviata.", "Recording started.")
        }
        "recording.stop" -> {
            val st = rec.stop()
            val took = clock(st.elapsedSec, ctx)
            ctx.t("Registrazione fermata dopo $took.", "Recording stopped after $took.")
        }
        "recording.flush" -> { rec.flush(); ctx.t("Blocco salvato e in caricamento.", "Chunk saved and uploading.") }
        "recording.note" -> {
            val text = call.slot<String>("text")?.trim().orEmpty()
            if (text.isEmpty()) ctx.t("Cosa devo annotare?", "What should I note?") else {
                rec.note(text); ctx.t("Nota aggiunta.", "Note added.")
            }
        }
        "recording.status" -> {
            val st = rec.status.value
            if (!st.recording) ctx.t("No, non sto registrando.", "No, I'm not recording.")
            else clock(st.elapsedSec, ctx).let { ctx.t("Sì, registro da $it.", "Yes, recording for $it.") }
        }
        else -> ""
    }

    private fun fail(intent: String, e: RecorderException, ctx: SkillContext): String = when (e.reason) {
        Reason.ALREADY_RECORDING -> ctx.t("Sto già registrando.", "I'm already recording.")
        Reason.NOT_RECORDING -> when (intent) {
            "recording.flush" -> ctx.t("Non c'è niente da salvare.", "There's nothing to save.")
            "recording.note" -> ctx.t("Non sto registrando: niente nota.", "I'm not recording, so no note.")
            else -> ctx.t("Non sto registrando.", "I'm not recording.")
        }
        Reason.NOT_CONFIGURED -> ctx.t("Il registratore non è configurato.", "The recorder is not set up.")
        Reason.NO_MIC -> ctx.t("Non posso usare il microfono adesso.", "I can't use the microphone right now.")
        Reason.FAILED -> ctx.t("Il registratore dice: ${e.message}.", "The recorder says: ${e.message}.")
    }

    companion object {
        private val NOTE_RE = Regex(
            "^(?:aggiungi (?:una )?nota|prendi nota|annota|segna|nota|add (?:a )?note|take (?:a )?note|note)" +
                "(?: che| di| che dice)?[ :]+(?<text>.+)$",
        )
        private val START_AS_RE = Regex(
            "^(?:inizia a registrare|avvia la registrazione|inizia la registrazione|registra(?: la riunione| la sessione)?" +
                "|start recording|record(?: the meeting| the session)?)" +
                "(?: come| con nome| chiamata| nella sessione| as| named| called| into(?: session)?)[ :]+(?<name>.+)$",
        )

        /** "12 minuti", "1 ore e 5 minuti", "40 secondi" (as the Linux assistant says it). */
        fun clock(seconds: Double, ctx: SkillContext): String {
            val s = seconds.roundToInt()
            val h = s / 3600
            val m = (s / 60) % 60
            return if (ctx.lang.canonical == Lang.IT) when {
                h > 0 -> if (m > 0) "$h ore e $m minuti" else "$h ore"
                m > 0 -> "$m minuti"
                else -> "${s % 60} secondi"
            } else when {
                h > 0 -> if (m > 0) "$h hours $m minutes" else "$h hours"
                m > 0 -> "$m minutes"
                else -> "${s % 60} seconds"
            }
        }
    }
}

internal fun SkillContext.t(it: String, en: String) = if (lang.canonical == Lang.IT) it else en
