package com.pawnai.assistant.sdk

import java.text.Normalizer

/**
 * Languages the assistant speaks and hears. STT/TTS locales map onto these.
 *
 * Skills write their replies and phrase templates in Italian and English only: [canonical] is the
 * language a skill should use (Italian for Italian, English for everything else), as on the Linux
 * assistant. The remote phraser translates canonical English into the spoken language when it is on.
 */
enum class Lang(val code: String, val tag: String, val englishName: String, val nativeName: String) {
    IT("it", "it-IT", "Italian", "italiano"),
    EN("en", "en-US", "English", "English"),
    FR("fr", "fr-FR", "French", "français"),
    DE("de", "de-DE", "German", "Deutsch"),
    ES("es", "es-ES", "Spanish", "español"),
    PT("pt", "pt-PT", "Portuguese", "português");

    /** The language of skill replies and templates for this spoken language. */
    val canonical: Lang get() = if (this == IT) IT else EN

    companion object {
        fun of(code: String): Lang = entries.firstOrNull { it.code == code.take(2).lowercase() } ?: EN
        fun ofOrNull(code: String?): Lang? = code?.let { c -> entries.firstOrNull { it.code == c.take(2).lowercase() } }
    }
}

/**
 * Text normalisation shared by every matcher: lowercase, strip accents, punctuation → space,
 * collapse whitespace. Templates and utterances go through the same function, so a template
 * written as "che ora è?" matches the STT output "Che ora e".
 */
object Text {
    private val combining = Regex("\\p{Mn}+")
    private val nonWord = Regex("[^a-z0-9 ]+")
    private val spaces = Regex("\\s+")

    fun normalize(s: String): String {
        val decomposed = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD)
        val noAccents = combining.replace(decomposed, "")
        return spaces.replace(nonWord.replace(noAccents, " "), " ").trim()
    }

    private val leadingFillers = listOf(
        "hey pawn", "ehi pawn", "ok pawn", "okay pawn", "pawn",
        "hey", "ehi", "ok", "okay", "allora", "senti", "ehm", "uhm", "um", "uh", "so", "well",
    )
    private val trailingFillers = mapOf(
        Lang.IT to listOf("per favore", "per piacere", "grazie", "pawn"),
        Lang.EN to listOf("please", "thank you", "thanks", "pawn"),
    )

    /** Remove wake-word leftovers and politeness that never change the meaning of a command. */
    fun stripFillers(normalized: String, lang: Lang): String {
        var s = normalized
        var changed = true
        while (changed) {
            changed = false
            for (f in leadingFillers) {
                if (s == f) break
                if (s.startsWith("$f ")) { s = s.removePrefix("$f "); changed = true }
            }
            for (f in trailingFillers.getValue(lang.canonical)) {
                if (s == f) break
                if (s.endsWith(" $f")) { s = s.removeSuffix(" $f"); changed = true }
            }
        }
        return s
    }

    private val fence = Regex("```.*?```", RegexOption.DOT_MATCHES_ALL)
    private val tableRule = Regex("^\\s*\\|?[\\s:-]+(\\|[\\s:-]+)+\\|?\\s*$")
    private val mdLink = Regex("\\[([^\\]]+)\\]\\([^)]+\\)")
    private val wikiLink = Regex("\\[\\[(?:[^\\]|]+\\|)?([^\\]]+)\\]\\]")
    private val listMark = Regex("^\\s*(?:[-*+•]|\\d+[.)]|#{1,6})\\s+")
    private val emphasis = Regex("(\\*\\*|__|\\*|_|~~|`)(?=\\S)(.+?)(?<=\\S)\\1")
    private val url = Regex("https?://\\S+")

    /**
     * Screen markdown → text for TTS: no symbols, one sentence per line or table row. Code blocks and
     * bare links are dropped; link text is kept. Port of the Linux assistant's `speakable()`.
     */
    fun speakable(markdown: String): String {
        var text = fence.replace(markdown, " ")
        text = wikiLink.replace(mdLink.replace(text, "$1"), "$1")
        text = url.replace(text, "")
        val lines = mutableListOf<String>()
        for (raw in text.lines()) {
            if (raw.isBlank() || tableRule.matches(raw)) continue
            var line = listMark.replace(raw, "")
            if ('|' in line) {
                line = line.trim().trim('|').split('|').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
            }
            line = emphasis.replace(line, "$2").trim()
            if (line.isNotEmpty()) lines += if (line.last() in ".!?…:;,") line else "$line."
        }
        return lines.joinToString(" ")
    }

    /** Normalised Levenshtein similarity in [0, 1]. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
    }
}
