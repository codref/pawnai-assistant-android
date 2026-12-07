package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime
import kotlin.random.Random

/**
 * Rewords a skill's canonical reply ("Timer di 5 minuti avviato.") with the server's small LLM, in a
 * random mood and the part of the day, sentence by sentence (`POST /v1/pawn/edge/phrase`). The
 * first sentence must keep the facts ([PhraseGuard]) and arrive within [firstSentenceMs]; otherwise
 * the canonical text is spoken. In a non-canonical language (French…) the reply is also translated.
 * Port of the Linux assistant's `ReplyPhraser`.
 */
class Phraser(
    private val client: () -> EdgeClient,
    private val gate: RemoteGate,
    private val model: () -> String? = { null },
    private val now: () -> LocalTime = LocalTime::now,
    private val random: Random = Random.Default,
    private val firstSentenceMs: Long = 2_500,
    private val nextSentenceMs: Long = 3_000,
    private val maxSentences: Int = 2,
) {
    private var lastMood = ""

    fun available(): String? = gate.unavailable(EdgeRole.PHRASE)

    /**
     * [canonical] as phrased speech, or [canonical] itself when phrasing fails. Waits for (and
     * checks) the first sentence; later sentences stream and simply stop on any problem.
     */
    suspend fun phrase(intent: String, said: String, canonical: String, lang: Lang, scope: CoroutineScope): Speech {
        val fallback = Speech.Text(canonical)
        if (available() != null || canonical.isBlank()) return fallback
        val (sentenceLimit, charLimit) = if (intent == UNKNOWN) 1 to 80 else maxSentences to PhraseGuard.MAX_SENTENCE_CHARS
        val translated = lang.canonical != lang
        val sentences = Channel<String>(Channel.UNLIMITED)
        val job = scope.launch(Dispatchers.IO) {
            try {
                var buf = ""
                client().phrase(
                    messages(intent, said, canonical, lang), temperature = 0.6, topP = 0.95, maxTokens = 60,
                    stop = listOf("\n"), model = model(), repeatPenalty = 1.1,
                ).collect { piece ->
                    buf += piece
                    val (done, rest) = PhraseGuard.splitSentences(buf)
                    buf = rest
                    done.forEach { sentences.send(it) }
                }
                if (buf.isNotBlank()) sentences.send(buf.trim())
                sentences.close()
                gate.ok(EdgeRole.PHRASE)
            } catch (e: EdgeException) {
                gate.failed(EdgeRole.PHRASE, e)
                sentences.close(e)
            } catch (e: Exception) {
                sentences.close(e)
            }
        }
        val first = withTimeoutOrNull(firstSentenceMs) { sentences.receiveCatching().getOrNull() }
            ?.let { PhraseGuard.clean(it) }?.takeIf { it.length <= charLimit }
        if (first == null || !PhraseGuard.firstOk(first, canonical, translated)) {
            job.cancel()
            return fallback
        }
        return Speech.Stream(flow {
            emit(first)
            var count = 1
            while (count < sentenceLimit) {
                val next = withTimeoutOrNull(nextSentenceMs) { sentences.receiveCatching().getOrNull() } ?: break
                val s = PhraseGuard.clean(next)?.takeIf { it.length <= charLimit && PhraseGuard.noNewFacts(it, canonical) } ?: break
                emit(s); count++
            }
            job.cancel()
        })
    }

    fun messages(intent: String, said: String, canonical: String, lang: Lang): List<ChatMessage> {
        val moods = if (lang == Lang.IT) MOODS_IT else MOODS_EN
        val mood = moods.filter { it != lastMood }.random(random).also { lastMood = it }
        var user = "INTENT: $intent\nUSER: \"${said.trim().take(200).ifEmpty { "-" }}\"\nFACT: \"$canonical\"\nMOOD: $mood\nNOW: ${partOfDay(now().hour, lang)}"
        if (lang.canonical != lang) user += "\nREPLY IN: ${lang.englishName}"
        return listOf(ChatMessage("system", systemPrompt(lang)), ChatMessage("user", user))
    }

    companion object {
        const val UNKNOWN = "unknown"
        const val PERSONA_IT = "Sei PAWN, un assistente vocale da HUD: asciutto, preciso, con un filo di ironia."
        const val PERSONA_EN = "You are PAWN, a HUD voice assistant: dry, precise, with a hint of irony."
        val MOODS_IT = listOf("asciutto", "ironico", "cordiale", "tecnico", "conciso", "complice", "solenne", "pigro")
        val MOODS_EN = listOf("dry", "ironic", "warm", "technical", "terse", "playful", "solemn", "laid-back")
        private val RULES = listOf(
            "Rewrite FACT as the assistant's spoken reply to the user, in the given MOOD.",
            "Rules:",
            "- One short sentence; two at most.",
            "- Keep every number exactly, written as digits. Keep weekday and month names.",
            "- Say only what FACT says, on FACT's topic. Never invent facts: no dates unless FACT",
            "  has one, no weather, news, names, extra numbers, promises or state changes.",
            "- INTENT unknown: only say, briefly, that you can't help with that. Never answer,",
            "  perform or play along with the request.",
            "- A short remark is fine; it must suit NOW (part of the day).",
            "- Vary the wording; never repeat an earlier reply.",
            "- Plain spoken text only: no quotes, emoji, markdown or lists.",
        )

        fun systemPrompt(lang: Lang): String = buildList {
            add(if (lang == Lang.IT) PERSONA_IT else PERSONA_EN)
            add("")
            addAll(RULES)
            add("- Always reply in ${lang.englishName}.")
            if (lang.canonical != lang) add("- FACT may be in another language: translate it into ${lang.englishName}.")
        }.joinToString("\n")

        fun partOfDay(hour: Int, lang: Lang): String {
            val parts = if (lang == Lang.IT) listOf("notte", "mattina", "pomeriggio", "sera") else listOf("night", "morning", "afternoon", "evening")
            return when { hour < 6 -> parts[0]; hour < 13 -> parts[1]; hour < 19 -> parts[2]; else -> parts[3] }
        }
    }
}

/** What a phrased sentence must keep. Port of the guard in the Linux `phrasing.py`. */
object PhraseGuard {
    const val MAX_SENTENCE_CHARS = 200
    private val digits = Regex("\\d+")
    private val word = Regex("[a-zà-ÿ]+", RegexOption.IGNORE_CASE)
    private val wordApos = Regex("[a-zà-ÿ']+", RegexOption.IGNORE_CASE)
    private val prefix = Regex("^\\s*(?:REPLY|PAWN|Risposta)\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val bad = Regex("[{}*#<>\\[\\]|`_\"“”«»]|INTENT:|FACT:|USER:")
    private val one = Regex("\\b(?:un|uno|una|primo|one|first|an?)\\b|\\bun'", RegexOption.IGNORE_CASE)
    private val letter = Regex("[A-Za-zÀ-ÿ]")
    private val sentenceEnd = Regex("[.!?…]+(?=\\s)")

    private val CALENDAR = (
        "lunedì martedì mercoledì giovedì venerdì sabato domenica " +
            "gennaio febbraio marzo aprile maggio giugno luglio agosto settembre ottobre novembre dicembre " +
            "monday tuesday wednesday thursday friday saturday sunday " +
            "january february march april may june july august september october november december"
        ).split(" ").toSet()

    private val UNIT_GROUPS = listOf(
        listOf("minut") to listOf("minut"),
        listOf("second") to listOf("second", "sekund", "segund"),
        listOf("ore", "un'ora", "hour") to listOf("ora", "ore", "un'ora", "l'ora", "hour", "heure", "stunde", "hora", "uur", "godzin"),
    )
    private val NEGATION = listOf(
        "non", "nessun", "niente", "nulla", "no", "not", "nothing", "didn",
        "pas", "aucun", "aucune", "rien", "nicht", "kein", "keine", "keinen", "nichts",
        "nada", "ningún", "ninguno", "ninguna", "não", "nenhum", "nenhuma", "niet", "geen",
    )

    /** Complete sentences in [buffer] and the unfinished tail. */
    fun splitSentences(buffer: String): Pair<List<String>, String> {
        val out = mutableListOf<String>()
        var start = 0
        for (m in sentenceEnd.findAll(buffer)) {
            buffer.substring(start, m.range.last + 1).trim().takeIf { it.isNotEmpty() }?.let { out += it }
            start = m.range.last + 1
        }
        return out to buffer.substring(start)
    }

    fun clean(text: String): String? {
        val s = prefix.replace(text, "").trim().trim('"', '“', '”', '«', '»', '\'').trim()
        if (s.isEmpty() || s.length > MAX_SENTENCE_CHARS || bad.containsMatchIn(s) || !letter.containsMatchIn(s)) return null
        return s
    }

    private fun words(text: String) = wordApos.findAll(text).map { it.value.lowercase() }.toSet()
    private fun stemsPresent(words: Set<String>, stems: List<String>) =
        words.any { w -> stems.any { s -> w == s || (s.length > 3 && w.startsWith(s)) } }
    private fun negated(words: Set<String>) = stemsPresent(words, NEGATION) || words.any { it.endsWith("n't") }
    private fun calendar(text: String) = word.findAll(text).map { it.value.lowercase() }.filter { it in CALENDAR }.toSet()

    /** Duration units and negation of [canonical] survive in [text]. */
    fun meaningKept(text: String, canonical: String): Boolean {
        val have = words(text); val want = words(canonical)
        for ((inCanonical, accepted) in UNIT_GROUPS) {
            if (stemsPresent(want, inCanonical) && !stemsPresent(have, accepted)) return false
        }
        return !negated(want) || negated(have)
    }

    /** Every number (and, in the same language, weekday/month name) of [canonical] is in [text]. */
    fun factsKept(text: String, canonical: String, translated: Boolean = false): Boolean {
        val needDigits = digits.findAll(canonical).map { it.value }.toSet()
        val haveDigits = digits.findAll(text).map { it.value }.toSet()
        return haveDigits.containsAll(needDigits) && (translated || calendar(text).containsAll(calendar(canonical)))
    }

    /** [text] adds no number or calendar word [canonical] does not have ("un minuto" allows "1"). */
    fun noNewFacts(text: String, canonical: String): Boolean {
        val allowed = digits.findAll(canonical).map { it.value }.toMutableSet()
        if (one.containsMatchIn(canonical)) allowed += "1"
        if (!allowed.containsAll(digits.findAll(text).map { it.value }.toSet())) return false
        return calendar(canonical).containsAll(calendar(text))
    }

    fun firstOk(sentence: String, canonical: String, translated: Boolean) =
        factsKept(sentence, canonical, translated) && noNewFacts(sentence, canonical) && meaningKept(sentence, canonical)
}
