package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Numbers

/**
 * What can be said to the player itself, on normalised text: shuffle, repeat, like, speed, the sleep
 * timer, "play here", "add this to playlist X". Vague ones ("mi piace", "più veloce") count only while
 * something plays: [match] says so with [Rule.needsMusic].
 */
object PlayerRules {
    data class Rule(val match: FastMatch, val needsMusic: Boolean)

    private const val THIS = "(?:quest[oa]|quello|quella|(?:quest[oa]|la|il|l)?\\s*(?:canzone|brano|pezzo|traccia|episodio|puntata|articolo|podcast)|quello che (?:sto ascoltando|suona)" +
        "|this|it|(?:this|the)\\s+(?:song|track|one|episode|article|podcast))"
    private const val OFF = "(?:togli|disattiva|spegni|ferma|basta|stop|turn off|disable|no|niente)"
    private const val ON = "(?:metti|attiva|accendi|turn on|enable|fai|usa)"
    private const val RANDOM = "(?:(?:la |il |lo )?(?:riproduzione |ordine |modalita )?(?:casuale|shuffle|shuffling))"

    private val SHUFFLE_OFF = Regex("^(?:$OFF $RANDOM|shuffle off|turn shuffle off|(?:torna |metti )?(?:in |all )ordine(?: normale)?)$")
    private val SHUFFLE_ON = Regex("^(?:(?:$ON (?:in )?)?$RANDOM|in ordine casuale|mescola(?:la)?(?: (?:la coda|le canzoni|i brani|tutto))?|shuffle (?:on|the queue|the songs|it|this)|turn shuffle on)$")
    private val REPEAT_OFF = Regex("^(?:$OFF (?:la )?(?:ripetizione|repeat|repeating)|non ripetere(?: piu)?|repeat off|dont repeat|don t repeat)$")
    private val REPEAT_ONE = Regex("^(?:ripeti (?:sempre )?$THIS|(?:metti|continua) $THIS (?:in loop|a ripetizione)|(?:repeat|loop) $THIS|repeat one)$")
    private val REPEAT_ALL = Regex("^(?:ripeti (?:tutto|tutta la coda|la coda|la playlist|l album|la collezione)|(?:repeat|loop) (?:all|everything|the queue|the playlist|the album)|repeat on)$")
    private val UNLIKE = Regex("^(?:non mi piace(?: piu)?(?: $THIS)?|(?:togli|rimuovi)(?: $THIS)? dai (?:preferiti|brani preferiti|brani che mi piacciono)|unlike(?: $THIS)?|i don t like $THIS|i dont like $THIS|remove $THIS from (?:my )?(?:favou?rites|liked(?: songs)?))$")
    private val LIKE = Regex("^(?:mi piace(?: molto)?(?: $THIS)?|(?:aggiungi|metti|salva)(?: $THIS)? (?:ai|nei|tra i) (?:preferiti|brani preferiti|brani che mi piacciono)|(?:i )?(?:like|love) $THIS|(?:add|save) $THIS to (?:my )?(?:favou?rites|liked(?: songs)?))$")
    private val HERE = Regex(
        "^(?:(?:suona|riproduci|metti|ascolta|fammi ascoltare|fallo suonare)(?:lo|la)? (?:qui|qua|su questo telefono|sul telefono)|(?:sposta|passa|porta)(?:la|lo)?(?: la (?:musica|riproduzione)| l audio)? (?:qui|qua|sul telefono)" +
            "|play (?:it |this )?(?:here|on this phone|on my phone)|(?:move|transfer|bring) (?:it|this|the music|playback) (?:here|to (?:this|my) phone))$",
    )
    private val ADD = listOf(
        Regex("^(?:aggiungi|metti|salva)\\s+(?:$THIS\\s+)?(?:alla|nella|a|in)\\s+(?:mia\\s+)?playlist\\s+(?:di\\s+)?(?<name>.+)$"),
        Regex("^(?:aggiungi|metti|salva)(?:la|lo)\\s+(?:alla|nella)\\s+(?:mia\\s+)?playlist\\s+(?<name>.+)$"),
        Regex("^(?:add|save|put)\\s+$THIS\\s+(?:to|in|on)\\s+(?:the\\s+|my\\s+)?playlist\\s+(?<name>.+)$"),
        Regex("^(?:add|save|put)\\s+$THIS\\s+(?:to|in|on)\\s+(?:the\\s+|my\\s+)?(?<name>.+?)\\s+playlist$"),
    )

    private val SLEEP_OFF = Regex("^(?:(?:$OFF|annulla|cancella|cancel) (?:il |the )?(?:timer di spegnimento|timer per dormire|sleep timer)|non spegner(?:ti|e) piu)$")
    private const val END = "(?:(?:(?:al)?la fine|alla fine|dopo|al termine)(?: di| del| della| dell)?|at the end of|after|when)"
    private const val STOP = "(?:ferma(?:ti)?|spegni(?:ti)?|interrompi|stop)(?: (?:la musica|la riproduzione|la radio|tutto|il podcast|playing|playback|the music|the radio))?"
    private val SLEEP_CHAPTER = Regex("^$STOP $END (?:questo |this |the )?(?:capitolo|chapter)$")
    private val SLEEP_TRACK = Regex("^$STOP $END (?:$THIS)(?: ends| is over)?$")
    private val SLEEP_IN = listOf(
        Regex("^(?:$STOP|smetti di suonare) (?:tra|fra|dopo|in|after) (?<time>.+)$"),
        Regex("^(?:(?:metti|imposta|set|start) (?:un |il |a |the )?)?(?:timer di spegnimento|timer per dormire|sleep timer)(?: (?:di|tra|fra|a|in|for|of|to))? (?<time>.+)$"),
    )

    private const val AT = "(?:a |al |alla |at )?"
    private val SPEED = Regex("^(?:(?:metti(?:la)?|imposta|riproduci|vai|play|set)(?: it| this| la| the)? ?)?$AT(?:velocita|speed)(?: (?:di|a|to|of|at))? (?<v>.+?)(?: x| volte| times)?$")
    private val SPEED_EN = Regex("^(?:play(?: it| this)?(?: at)? )?(?<v>.+?)(?: x)? speed$")
    private val FASTER = setOf("piu veloce", "vai piu veloce", "piu velocemente", "accelera", "faster", "speed up", "play faster", "go faster", "speed it up")
    private val SLOWER = setOf("piu lento", "vai piu piano", "piu lentamente", "rallenta", "slower", "slow down", "play slower", "go slower", "slow it down")
    private val SPEED_WORDS = mapOf(
        "normale" to 1f, "normal" to 1f, "uno" to 1f, "one" to 1f, "1" to 1f, "doppia" to 2f, "double" to 2f, "due" to 2f, "two" to 2f, "2" to 2f, "3" to 3f,
        "uno e mezzo" to 1.5f, "una volta e mezza" to 1.5f, "uno e mezza" to 1.5f, "one and a half" to 1.5f, "mezza" to 0.5f, "half" to 0.5f,
        "uno e due" to 1.2f, "uno e venticinque" to 1.25f, "uno e settantacinque" to 1.75f,
    )

    fun match(text: String, lang: Lang): Rule? {
        fun sure(id: String, vararg slots: Pair<String, Any>) = Rule(FastMatch(id, mapOf(*slots)), needsMusic = false)
        fun playing(id: String, vararg slots: Pair<String, Any>) = Rule(FastMatch(id, mapOf(*slots)), needsMusic = true)
        for (re in ADD) re.matchEntire(text)?.let { return sure("media.add", "playlist" to it.groups["name"]!!.value.trim()) }
        if (HERE.matches(text)) return sure("media.here")
        if (SHUFFLE_OFF.matches(text)) return playing("media.shuffle", "on" to "no")
        if (SHUFFLE_ON.matches(text)) return playing("media.shuffle", "on" to "yes")
        if (REPEAT_OFF.matches(text)) return playing("media.repeat", "mode" to "off")
        if (REPEAT_ALL.matches(text)) return playing("media.repeat", "mode" to "all")
        if (REPEAT_ONE.matches(text)) return playing("media.repeat", "mode" to "one")
        if (UNLIKE.matches(text)) return playing("media.like", "on" to "no")
        if (LIKE.matches(text)) return playing("media.like", "on" to "yes")
        if (SLEEP_OFF.matches(text)) return sure("media.sleep", "at" to "off")
        if (SLEEP_CHAPTER.matches(text)) return playing("media.sleep", "at" to "chapter")
        if (SLEEP_TRACK.matches(text)) return playing("media.sleep", "at" to "track")
        for (re in SLEEP_IN) re.matchEntire(text)?.let { m ->
            val s = duration(m.groups["time"]!!.value, lang) ?: return@let
            return playing("media.sleep", "minutes" to ((s + 59) / 60))
        }
        if (text in FASTER) return playing("media.speed", "change" to "faster")
        if (text in SLOWER) return playing("media.speed", "change" to "slower")
        (SPEED.matchEntire(text) ?: SPEED_EN.matchEntire(text))?.let { m -> speed(m.groups["v"]!!.value)?.let { return playing("media.speed", "speed" to it) } }
        return null
    }

    /** "1 5" (the point is gone from normalised text), "uno e mezzo", "2". */
    fun speed(words: String): String? {
        val w = words.trim()
        val v = SPEED_WORDS[w] ?: Regex("^([0-3])[ .,](\\d{1,2})$").matchEntire(w)?.let { "${it.groupValues[1]}.${it.groupValues[2]}".toFloat() }
            ?: Regex("^(?:uno|one) (?:virgola|punto|point) (?:e )?(\\w+)$").matchEntire(w)?.let { DECIMALS[it.groupValues[1]] }
        return v?.takeIf { it in 0.5f..3f }?.toString()
    }

    private val DECIMALS = mapOf("due" to 1.2f, "two" to 1.2f, "2" to 1.2f, "venticinque" to 1.25f, "25" to 1.25f, "cinque" to 1.5f, "five" to 1.5f, "5" to 1.5f, "settantacinque" to 1.75f, "75" to 1.75f, "otto" to 1.8f, "eight" to 1.8f, "8" to 1.8f)

    private fun duration(text: String, lang: Lang): Int? =
        (Numbers.parseDuration(text, lang) ?: Numbers.parseDuration(text, if (lang.canonical == Lang.IT) Lang.EN else Lang.IT))?.takeIf { it > 0 }
}
