package com.pawnai.assistant.sdk

/** Spoken number and duration parsing for Italian and English (digits always accepted). */
object Numbers {

    private val itUnits = mapOf(
        "zero" to 0, "uno" to 1, "un" to 1, "una" to 1, "due" to 2, "tre" to 3, "quattro" to 4,
        "cinque" to 5, "sei" to 6, "sette" to 7, "otto" to 8, "nove" to 9, "dieci" to 10,
        "undici" to 11, "dodici" to 12, "tredici" to 13, "quattordici" to 14, "quindici" to 15,
        "sedici" to 16, "diciassette" to 17, "diciotto" to 18, "diciannove" to 19,
    )
    private val itTens = listOf(
        "venti" to 20, "trenta" to 30, "quaranta" to 40, "cinquanta" to 50,
        "sessanta" to 60, "settanta" to 70, "ottanta" to 80, "novanta" to 90,
    )
    private val enSmall = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40,
        "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )

    /** One Italian number word, e.g. "ventitre", "trentotto", "duemilacinquecento". */
    fun italianWord(w: String): Int? {
        if (w.isEmpty()) return null
        itUnits[w]?.let { return it }
        if (w.startsWith("mille")) {
            val rest = w.removePrefix("mille")
            return if (rest.isEmpty()) 1000 else italianWord(rest)?.takeIf { it < 1000 }?.plus(1000)
        }
        val mila = w.indexOf("mila")
        if (mila > 0) {
            val left = italianWord(w.substring(0, mila))?.takeIf { it in 2..999 } ?: return null
            val rest = w.substring(mila + 4)
            val r = if (rest.isEmpty()) 0 else italianWord(rest)?.takeIf { it < 1000 } ?: return null
            return left * 1000 + r
        }
        val cento = w.indexOf("cento")
        if (cento >= 0) {
            val left = if (cento == 0) 1 else italianWord(w.substring(0, cento))?.takeIf { it in 2..9 } ?: return null
            val rest = w.substring(cento + 5)
            val r = if (rest.isEmpty()) 0 else italianWord(rest)?.takeIf { it < 100 } ?: return null
            return left * 100 + r
        }
        for ((name, v) in itTens) {
            if (w == name) return v
            if (w.startsWith(name)) {
                itUnits[w.substring(name.length)]?.takeIf { it in 1..9 }?.let { return v + it }
            }
            val elided = name.dropLast(1) // vent-uno, trent-otto
            if (w.startsWith(elided)) {
                val rest = w.substring(elided.length)
                if (rest in setOf("uno", "un", "una", "otto")) return v + itUnits.getValue(rest)
            }
        }
        return null
    }

    /**
     * Parse a number starting at [start]. Returns (value, tokensConsumed) or null.
     * Handles digits, Italian compound words (also when STT splits "venti cinque") and English
     * phrases like "two hundred and five".
     */
    fun parseAt(tokens: List<String>, start: Int, lang: Lang): Pair<Int, Int>? {
        if (start >= tokens.size) return null
        val first = tokens[start]
        first.toIntOrNull()?.let { return it to 1 }
        return when (lang.canonical) {
            Lang.IT -> {
                val v = italianWord(first) ?: return null
                val next = tokens.getOrNull(start + 1)?.let { itUnits[it] }
                if (v >= 20 && v % 10 == 0 && v < 100 && next != null && next in 1..9) v + next to 2 else v to 1
            }
            else -> parseEnglish(tokens, start)
        }
    }

    private fun parseEnglish(tokens: List<String>, start: Int): Pair<Int, Int>? {
        var total = 0
        var current = 0
        var i = start
        var any = false
        while (i < tokens.size) {
            val t = tokens[i]
            val small = enSmall[t]
            when {
                small != null -> { current += small; any = true }
                t == "hundred" && any -> current = maxOf(current, 1) * 100
                t == "thousand" && any -> { total += maxOf(current, 1) * 1000; current = 0 }
                t == "and" && any && tokens.getOrNull(i + 1)?.let { enSmall.containsKey(it) } == true -> {}
                else -> break
            }
            i++
        }
        return if (any) (total + current) to (i - start) else null
    }

    /** The whole text must be a number. */
    fun parseWhole(text: String, lang: Lang): Int? {
        val tokens = Text.normalize(text).split(' ').filter { it.isNotEmpty() }
        val (v, n) = parseAt(tokens, 0, lang) ?: return null
        return if (n == tokens.size) v else null
    }

    private val units = mapOf(
        Lang.IT to mapOf(
            "ora" to 3600, "ore" to 3600, "h" to 3600,
            "minuto" to 60, "minuti" to 60, "min" to 60,
            "secondo" to 1, "secondi" to 1, "sec" to 1,
        ),
        Lang.EN to mapOf(
            "hour" to 3600, "hours" to 3600, "hr" to 3600, "hrs" to 3600, "h" to 3600,
            "minute" to 60, "minutes" to 60, "min" to 60, "mins" to 60,
            "second" to 1, "seconds" to 1, "sec" to 1, "secs" to 1,
        ),
    )
    private val connectors = mapOf(
        Lang.IT to setOf("e", "di", "per", "da"),
        Lang.EN to setOf("and", "for", "of"),
    )
    private val phrases = mapOf(
        Lang.IT to listOf(
            "tre quarti d ora" to 2700, "un quarto d ora" to 900, "quarto d ora" to 900,
            "mezz ora" to 1800, "mezza ora" to 1800, "mezzora" to 1800,
        ),
        Lang.EN to listOf(
            "three quarters of an hour" to 2700, "a quarter of an hour" to 900,
            "quarter of an hour" to 900, "quarter hour" to 900,
            "half an hour" to 1800, "half hour" to 1800,
        ),
    )
    private val halfSuffix = mapOf(
        Lang.IT to listOf(listOf("e", "mezza"), listOf("e", "mezzo")),
        Lang.EN to listOf(listOf("and", "a", "half"), listOf("and", "half")),
    )

    /**
     * Parse a spoken duration into seconds: "5 minuti", "un'ora e mezza", "1 ora e 30",
     * "two minutes and thirty seconds", "half an hour". A bare number means minutes; a bare
     * number after a unit means the next smaller unit. Every token must be understood.
     */
    fun parseDuration(text: String, spoken: Lang): Int? {
        val lang = spoken.canonical
        val tokens = Text.normalize(text).split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val unitMap = units.getValue(lang)
        var i = 0
        var total = 0
        var lastUnit = 0
        var consumedAny = false
        loop@ while (i < tokens.size) {
            val t = tokens[i]
            for ((phrase, secs) in phrases.getValue(lang)) {
                val p = phrase.split(' ')
                if (tokens.subList(i, minOf(tokens.size, i + p.size)) == p) {
                    total += secs; lastUnit = 60; i += p.size; consumedAny = true
                    continue@loop
                }
            }
            if (t in connectors.getValue(lang)) { i++; continue }
            val num: Pair<Int, Int>? = when {
                lang == Lang.EN && (t == "a" || t == "an") && tokens.getOrNull(i + 1) in unitMap -> 1 to 1
                else -> parseAt(tokens, i, lang)
            }
            if (num == null) return null
            val (value, n) = num
            i += n
            val unit = tokens.getOrNull(i)?.let { unitMap[it] }
            if (unit != null) {
                i++
                total += value * unit
                lastUnit = unit
                for (suffix in halfSuffix.getValue(lang)) {
                    if (tokens.subList(i, minOf(tokens.size, i + suffix.size)) == suffix) {
                        total += unit / 2; i += suffix.size; break
                    }
                }
            } else {
                // bare number: minutes on its own, otherwise the unit below the previous one
                val implied = when (lastUnit) { 0 -> 60; 3600 -> 60; 60 -> 1; else -> return null }
                total += value * implied
                lastUnit = implied
            }
            consumedAny = true
        }
        return if (consumedAny && total > 0) total else null
    }

    /**
     * The longest duration said inside [text] ("fra dieci minuti spegni il forno" → 600), or null.
     * Needs a unit: a bare number, or the "un" of "un timer", is not a duration here.
     */
    fun findDuration(text: String, spoken: Lang): Int? {
        val lang = spoken.canonical
        val tokens = Text.normalize(text).split(' ').filter { it.isNotEmpty() }
        val unitMap = units.getValue(lang)
        for (size in minOf(tokens.size, MAX_DURATION_WORDS) downTo 1) for (start in 0..tokens.size - size) {
            val window = tokens.subList(start, start + size)
            val said = window.joinToString(" ")
            if (window.none { it in unitMap } && phrases.getValue(lang).none { (p, _) -> " $said ".contains(" $p ") }) continue
            parseDuration(said, lang)?.let { return it }
        }
        return null
    }

    private const val MAX_DURATION_WORDS = 10
}

/** Speakable durations: "5 minuti", "un'ora e 30 minuti", "two hours and a minute". */
object Durations {
    fun speak(seconds: Int, spoken: Lang): String {
        val lang = spoken.canonical
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        val parts = buildList {
            if (h > 0) add(part(h, lang, "un'ora", "ore", "an hour", "hours"))
            if (m > 0) add(part(m, lang, "un minuto", "minuti", "a minute", "minutes"))
            if (s > 0) add(part(s, lang, "un secondo", "secondi", "a second", "seconds"))
        }
        val and = if (lang == Lang.IT) " e " else " and "
        return when (parts.size) {
            0 -> part(0, lang, "", "secondi", "", "seconds")
            1 -> parts[0]
            else -> parts.dropLast(1).joinToString(", ") + and + parts.last()
        }
    }

    private fun part(n: Int, lang: Lang, itOne: String, itMany: String, enOne: String, enMany: String) =
        if (lang == Lang.IT) (if (n == 1) itOne else "$n $itMany") else (if (n == 1) enOne else "$n $enMany")
}
