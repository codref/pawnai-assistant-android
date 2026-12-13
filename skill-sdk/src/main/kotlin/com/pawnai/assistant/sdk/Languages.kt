package com.pawnai.assistant.sdk

import java.text.Normalizer

/**
 * Spoken language names and a cheap text-based language guess. Port of the Linux assistant's
 * `lang.py` (`LANG_ALIASES`, `resolve_alias`, `guess_from_text`).
 */
object Languages {
    /** Spoken names (any of our languages) → code. Keys are accent-free, lowercase, a–z only. */
    val ALIASES: Map<String, String> = buildMap {
        fun add(code: String, vararg names: String) = names.forEach { put(it, code) }
        add("it", "italiano", "italiana", "italian", "italien", "italienisch")
        add("en", "inglese", "english", "anglais", "englisch", "ingles")
        add("fr", "francese", "french", "francais", "franzosisch", "frances")
        add("de", "tedesco", "german", "allemand", "deutsch", "aleman")
        add("es", "spagnolo", "spanish", "espagnol", "spanisch", "espanol")
        add("pt", "portoghese", "portuguese", "portugais", "portugues")
    }

    private val combining = Regex("\\p{Mn}+")
    private val nonLetters = Regex("[^a-z]")

    /** "inglese", "English", "français", "fr" → the code; null when it is not one of our languages. */
    fun resolveAlias(word: String): String? {
        val w = nonLetters.replace(combining.replace(Normalizer.normalize(word.lowercase(), Normalizer.Form.NFKD), ""), "")
        if (Lang.entries.any { it.code == w }) return w
        return ALIASES[w]
    }

    private val STOPWORDS: Map<String, Set<String>> = mapOf(
        "it" to setOf(
            "il", "lo", "la", "gli", "le", "di", "che", "è", "e", "un", "una", "per", "non", "mi", "ci", "sono", "ho", "hai", "del",
            "della", "al", "alla", "con", "come", "cosa", "quanto", "dimmi", "metti", "accendi", "spegni", "ore", "oggi",
            "dalla", "dal", "nella", "nel", "sul", "sulla", "dei", "delle", "quello", "quella", "questo", "questa", "qualcosa",
            "quale", "quali", "dove", "perché", "anche", "più", "fammi", "riproduci", "ascolta", "ascoltiamo", "apri", "chiudi",
            "imposta", "annulla", "ferma", "raccontami", "vorrei", "voglio", "facciamo", "parliamo", "abbiamo", "posso", "puoi",
            "in", "da", "su", "tra", "fra", "sei", "sai", "fai", "ti", "si", "ma", "mio", "mia", "tuo", "tua", "domani", "ieri",
            "adesso", "ancora", "sempre", "già", "ecco", "grazie",
        ),
        "en" to setOf(
            "the", "a", "an", "is", "are", "what", "how", "to", "of", "and", "in", "on", "for", "you", "it", "me", "my", "please",
            "set", "turn", "time", "today", "i", "do", "can", "from", "with", "this", "that", "some", "which", "where", "there",
            "tell", "play", "open", "close", "cancel", "want", "would", "like", "we", "have",
        ),
        "fr" to setOf(
            "le", "la", "les", "de", "des", "du", "et", "est", "un", "une", "que", "qui", "pour", "pas", "je", "tu", "il", "vous",
            "me", "mets", "quelle", "quel", "heure", "aujourd", "hui", "c",
        ),
        "de" to setOf(
            "der", "die", "das", "und", "ist", "ein", "eine", "nicht", "ich", "du", "wie", "spät", "was", "mir", "bitte", "auf",
            "zu", "den", "mit", "heute", "es",
        ),
        "es" to setOf(
            "el", "la", "los", "las", "de", "que", "y", "es", "un", "una", "por", "para", "no", "me", "qué", "cuánto", "hora",
            "hoy", "pon", "dime", "está",
        ),
        "pt" to setOf(
            "o", "a", "os", "as", "de", "que", "e", "é", "um", "uma", "para", "não", "me", "horas", "hoje", "está", "você", "do", "da",
        ),
    )

    private val wordRe = Regex("[\\p{L}\\p{N}_']+")

    /**
     * The allowed language whose function words [text] uses most, with its share of the hits.
     * (null, 0) when unsure (no hits or a tie). The first word known to only one language counts
     * three times, so a quoted title in another language does not flip the guess (a shared word like
     * "in" gets no bonus).
     */
    fun guessFromText(text: String, allowed: Collection<String>): Pair<String?, Double> {
        val words = wordRe.findAll(text.lowercase()).flatMap { it.value.split('\'') }.filter { it.isNotEmpty() }.toList()
        if (words.isEmpty()) return null to 0.0
        val known = allowed.mapNotNull { c -> STOPWORDS[c]?.let { c to it } }.toMap()
        if (known.isEmpty()) return null to 0.0
        val unique = words.toSet()
        val scores = known.mapValues { (_, vocab) -> unique.count { it in vocab } }.toMutableMap()
        words.firstOrNull { w -> known.values.count { w in it } == 1 }?.let { first ->
            for ((code, vocab) in known) if (first in vocab) scores[code] = scores.getValue(code) + 2
        }
        val total = scores.values.sum()
        val (best, top) = scores.maxBy { it.value }.toPair()
        if (total == 0 || top == 0 || scores.values.count { it == top } > 1) return null to 0.0
        return best to top.toDouble() / total
    }
}

/** The user's language choice: the allowed set and a lock ("auto" or a code). Implemented by the app. */
interface LanguageControl {
    /** Codes the user enabled, default first. */
    fun allowed(): List<Lang>
    /** "auto" or a code. */
    fun mode(): String
    /** "auto" or an allowed code; false when not allowed. */
    fun setMode(mode: String): Boolean

    companion object {
        const val AUTO = "auto"
    }
}
