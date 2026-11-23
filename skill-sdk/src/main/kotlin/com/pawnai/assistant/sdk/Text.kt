package com.pawnai.assistant.sdk

import java.text.Normalizer

/** Languages the assistant understands. STT/TTS locales map onto these. */
enum class Lang(val code: String) {
    IT("it"),
    EN("en");

    companion object {
        fun of(code: String): Lang = entries.firstOrNull { it.code == code.take(2).lowercase() } ?: EN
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
            for (f in trailingFillers.getValue(lang)) {
                if (s == f) break
                if (s.endsWith(" $f")) { s = s.removeSuffix(" $f"); changed = true }
            }
        }
        return s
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
