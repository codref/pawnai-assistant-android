package com.pawnai.assistant.skills.recording

import com.pawnai.assistant.sdk.AmbientControl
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
import com.pawnai.assistant.sdk.TakeOptions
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
    private val ambient: AmbientControl? = null,
) : Skill {
    override val manifest = SkillManifest(
        id = "recording",
        name = mapOf(Lang.IT to "Registratore", Lang.EN to "Recorder"),
        summary = mapOf(Lang.IT to "registrare le riunioni", Lang.EN to "record meetings"),
        cues = mapOf(Lang.IT to listOf("registra*"), Lang.EN to listOf("record*")),
    )

    override val intents = listOf(
        intent("recording.start") {
            description = "The user wants to start recording the meeting (session name if said)"
            slot("name", SlotType.FreeText(), "Session name, e.g. standup", required = false)
            slot("live", SlotType.FreeText(maxLength = 5), "true when the user wants a live transcript while recording", required = false)
            phrases(Lang.IT, "inizia a registrare", "(inizia|avvia|fai partire) la registrazione", "registra la (riunione|sessione)", "registra")
            phrases(Lang.EN, "start recording", "record the (meeting|session)", "start a recording")
        },
        intent("recording.stop") {
            description = "The user wants to stop the recording"
            confirm("Fermo la registrazione?", "Stop the recording?")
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
            slot("text", SlotType.FreeText(maxLength = 500), "The note text", ask = "Cosa devo annotare?" to "What should I note down?")
            examples("annota nella registrazione che il budget è approvato", "note for the recording: ask Marco")
            phrase = false
        },
        intent("recording.status") {
            description = "The user asks if a recording is running"
            phrases(Lang.IT, "stai registrando", "da quanto stai registrando", "sei in registrazione")
            phrases(Lang.EN, "are you recording", "how long have you been recording")
        },
        intent("recording.ambient") {
            description = "The user turns always-on ambient conversation recording on or off"
            slot("action", SlotType.FreeText(maxLength = 10), "on | off", required = false)
            phrase = false
            phrases(Lang.IT, "registra in automatico le conversazioni")
        },
        intent("recording.ambient_discard") {
            description = "The user wants the conversation being recorded automatically to be thrown away"
            confirm("Butto via questa registrazione?", "Throw this recording away?")
            phrase = false
            phrases(Lang.IT, "scarta questa conversazione", "non registrare questa conversazione", "butta via questa registrazione")
            phrases(Lang.EN, "discard this conversation")
        },
        intent("recording.ambient_cut") {
            description = "The user wants the conversation being recorded automatically to be closed now, kept and sent"
            phrase = false
            phrases(Lang.IT, "chiudi e invia questa conversazione", "taglia qui la registrazione ambientale", "salva questa conversazione e ricomincia")
            phrases(Lang.EN, "cut and send this conversation")
        },
    )

    override fun fastMatch(text: String, lang: Lang): FastMatch? {
        if (active()) {
            NOTE_RE.matchEntire(text)?.groups?.get("text")?.value?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { return FastMatch("recording.note", mapOf("text" to it)) }
        }
        LIVE_RE.matchEntire(text)?.let { m ->
            val name = m.groups["name"]?.value?.trim()?.takeIf { it.isNotEmpty() }
            return FastMatch("recording.start", buildMap { put("live", "true"); name?.let { put("name", it) } })
        }
        START_AS_RE.matchEntire(text)?.groups?.get("name")?.value?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { return FastMatch("recording.start", mapOf("name" to it)) }
        AMBIENT_RE.matchEntire(text)?.let { m ->
            return FastMatch("recording.ambient", mapOf("action" to if (m.groupValues[1] in OFF_VERBS) "off" else "on"))
        }
        return null
    }

    override fun active(): Boolean = recorder?.status?.value?.recording == true

    override fun situation(ctx: SkillContext) = if (active()) "a recording is running" else null

    private fun recorder(ctx: SkillContext) = ctx.services.get<RecorderControl>() ?: recorder

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        if (call.intentId.startsWith("recording.ambient")) return SkillResult.say(ambient(call, ctx))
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
            val live = call.slot<Any>("live")?.toString()?.lowercase() in TRUE_WORDS
            val st = if (live) rec.start(name, TakeOptions(live = true)) else rec.start(name)
            when {
                live && name != null -> ctx.t("Registrazione in diretta avviata in ${st.label}: la trascrizione arriva mentre parlate.",
                    "Live recording started in ${st.label}: the transcript comes in as you talk.")
                live -> ctx.t("Registrazione in diretta avviata: la trascrizione arriva mentre parlate.",
                    "Live recording started: the transcript comes in as you talk.")
                name != null -> ctx.t("Registrazione avviata in ${st.label}.", "Recording started in ${st.label}.")
                else -> ctx.t("Registrazione avviata.", "Recording started.")
            }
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
            if (!st.recording) ambientStatus(ctx) ?: ctx.t("No, non sto registrando.", "No, I'm not recording.")
            else clock(st.elapsedSec, ctx).let { ctx.t("Sì, registro da $it.", "Yes, recording for $it.") }
        }
        else -> ""
    }

    private suspend fun ambient(call: Invocation, ctx: SkillContext): String {
        val amb = ctx.services.get<AmbientControl>() ?: ambient
            ?: return ctx.t("L'ascolto ambientale non è configurato.", "Ambient recording is not configured.")
        return when (call.intentId) {
            "recording.ambient" -> {
                val on = call.slot<String>("action")?.trim()?.lowercase() !in OFF_WORDS
                try {
                    amb.setEnabled(on)
                } catch (e: RecorderException) {
                    return fail(call.intentId, e, ctx)
                }
                if (on) ctx.t("Ascolto ambientale attivo: registro le conversazioni da solo.", "Ambient recording on: I'll record conversations by myself.")
                else ctx.t("Ascolto ambientale spento.", "Ambient recording off.")
            }
            "recording.ambient_discard" -> {
                val target = amb.current() ?: amb.candidates().firstOrNull { it.state in OPEN_STATES }
                    ?: return ctx.t("Non c'è nessuna conversazione da scartare.", "There's no conversation to discard.")
                if (target.state == "discarded") return ctx.t("È già scartata.", "It's already discarded.")
                try {
                    amb.discard(target.id)
                    ctx.t("Conversazione scartata.", "Conversation discarded.")
                } catch (e: IllegalStateException) {
                    ctx.t("È già stata inviata, non posso più scartarla.", "It was already sent; I can't discard it.")
                }
            }
            "recording.ambient_cut" -> {
                val c = amb.cut() ?: return ctx.t("Non c'è nessuna conversazione in corso.", "There's no conversation in progress.")
                when {
                    c.state == "discarded" ->
                        ctx.t("Era già scartata: non invio niente e ricomincio ad ascoltare.", "It was already discarded: nothing sent, listening again.")
                    !amb.canUpload ->
                        ctx.t("Chiusa e tenuta sul telefono come ${c.label}: S3 non è configurato, quindi non l'ho inviata.",
                            "Closed and kept on the phone as ${c.label}: S3 isn't set up, so it wasn't sent.")
                    else -> ctx.t("Chiusa, la invio come ${c.label}.", "Closed, sending it as ${c.label}.")
                }
            }
            else -> ""
        }
    }

    /** Not taking a session: what ambient listening is doing, or null when it is off. */
    private fun ambientStatus(ctx: SkillContext): String? {
        val amb = ctx.services.get<AmbientControl>() ?: ambient ?: return null
        if (!amb.enabled) return null
        val open = amb.current()?.takeIf { it.state != "discarded" }
        return if (open == null) ctx.t("Nessuna sessione, ma l'ascolto ambientale è attivo: aspetto una conversazione.",
            "No session, but ambient listening is on: waiting for a conversation.")
        else ctx.t("Nessuna sessione, ma l'ascolto ambientale sta registrando una conversazione.",
            "No session, but ambient listening is recording a conversation.")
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

        // "registra in diretta [come standup]", "record live [as standup]"
        private val LIVE_RE = Regex(
            "^(?:registra|inizia a registrare|avvia la registrazione|inizia la registrazione|start recording|record)" +
                " (?:in diretta|dal vivo|con (?:la )?trascrizione (?:in diretta|live)|live|with (?:a )?live transcript)" +
                "(?:(?: come| con nome| chiamata| as| named| called)[ :]+(?<name>.+))?$",
        )
        private val TRUE_WORDS = setOf("true", "yes", "si", "sì", "1", "live")

        // "attiva / disattiva l'ascolto ambientale", "enable / disable ambient recording"
        private val AMBIENT_RE = Regex(
            "^(attiva|disattiva|accendi|spegni|enable|disable|turn on|turn off)" +
                " (?:l'|l |la |the )?(?:ascolto ambientale|registrazione ambientale|registrazione automatica|ambient recording|ambient mode)$",
        )
        private val OFF_VERBS = setOf("disattiva", "spegni", "disable", "turn off")
        private val OFF_WORDS = setOf("off", "disable", "disattiva", "spegni", "ferma", "stop", "false", "no")
        private val OPEN_STATES = setOf("promoted", "checking", "listening")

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
