package com.pawnai.assistant.skills.pawn

/**
 * Dictated notes and reminders, as heard: port of `parse_drop`, `split_when`, `readback` and
 * `parse_remind` in the Linux assistant (`commands/builtin/pawn`). Matching is on the raw text:
 * normalising would erase the colon. The time phrase goes to pawn-server as said; the server
 * resolves it. Shared examples: `contracts/utterances/shared.fixtures`.
 */
object NoteParser {
    /** [whenSaid]: the time phrase ("domani alle 9"), null if none. [loose]: a verb with no colon ("annota …"). */
    data class Note(val text: String, val whenSaid: String?, val loose: Boolean)
    data class Reminder(val text: String, val whenSaid: String?)

    fun drop(utterance: String): Note? {
        val m = DROP.matchEntire(utterance) ?: return null
        val body = m.groups["text"]!!.value
        val loose = m.groups["loose"] != null
        if (loose && LOOSE_SKIP.containsMatchIn(body)) return null
        return Note(body, trailingWhen(body), loose)
    }

    /**
     * A time phrase that ends the note ("… domani"), or a clock or relative time that starts it
     * ("alle 9 …"). A bare day at the start ("domani piove") or a time mid-sentence is part of the note.
     */
    fun trailingWhen(body: String): String? {
        val text = body.trim()
        WHEN_END.find(text)?.takeIf { it.range.first > 0 }?.let { return it.groups["when"]!!.value.trim() }
        val start = WHEN_START.matchAt(text, 0) ?: return null
        val said = start.groups["when"]!!.value
        return said.trim().takeIf { CLOCK_OR_RELATIVE.containsMatchIn(said) && text.substring(start.range.last + 1).trim(' ', ',', '.', ';', ':').isNotEmpty() }
    }

    /** "ricordami tra qualche ora di chiamare Anna". Null without something to remember ("ricordami tra dieci minuti" is a timer). */
    fun reminder(utterance: String): Reminder? {
        val head = REMIND_HEAD.find(utterance) ?: return null
        var rest = utterance.substring(head.range.last + 1)
        var linked = LINKED.containsMatchIn(rest)
        rest = rest.trimStart(*LEAD)
        var said: String? = null
        WHEN_START.matchAt(rest, 0)?.let {
            said = it.groups["when"]!!.value
            val after = rest.substring(it.range.last + 1)
            linked = linked || LINKED.containsMatchIn(after)
            rest = after.trimStart(*LEAD)
        }
        if (REMIND_SKIP.containsMatchIn(rest)) return null
        val link = REMIND_LINK.matchAt(rest, 0)
        if (link != null) rest = rest.substring(link.range.last + 1) else if (!linked && said == null) return null
        var body = REMIND_TAIL.replace(rest, "").trim()
        if (body.isEmpty() || REMIND_SKIP.containsMatchIn(body)) return null
        if (said == null) {
            val end = WHEN_END.find(body)?.takeIf { it.range.first > 0 }
            if (end != null) {
                said = end.groups["when"]!!.value
                body = body.substring(0, end.range.first).trim()
            } else said = WHEN_ANY.find(body)?.groups?.get("when")?.value
        }
        return Reminder(body, said?.trim())
    }

    /** What a model put in the text slot, without the head it often keeps ("Ricordami di …"). */
    fun stripReminderHead(text: String): String = REMIND_STRIP.replaceFirst(text.trim(), "").trim()

    /** The note as pawn says it back: no `!task` marker or end punctuation, at most 12 words. */
    fun readback(text: String): String {
        val words = text.replaceFirst(TASK, "").split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = words.take(READBACK_WORDS).joinToString(" ").trimEnd(' ', '.', '!', '?', ',', ';', ':')
        return if (words.size > READBACK_WORDS) "$out…" else out
    }

    private const val READBACK_WORDS = 12
    private val LEAD = charArrayOf(' ', '\t', ',', ':', ';', '.')
    private val I = setOf(RegexOption.IGNORE_CASE)
    private val TASK = Regex("^\\s*!task\\b", I)

    private const val HEAD = "^\\s*(?:(?:ok|okay|ehi|hey|pawn)\\b[\\s,.!]*)*"
    private const val DROP_NOUNS = "nota|note|drop"
    // With the clitic forms ("segnati", "annotamelo") and the doubled consonant speech recognition writes.
    private const val DROP_VERBS = "(?:appunta|annott?a|segna)(?:ti|mi|telo|melo|lo)?|prendi\\s+nota|take\\s+a\\s+note|note\\s+down"
    private val DROP = Regex(
        HEAD + "(?:(?:$DROP_VERBS|$DROP_NOUNS)\\s*[:,]\\s*|(?<loose>$DROP_VERBS)\\s+(?:(?:che|di|that)\\s+)?)(?<text>\\S.*?)\\s*$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    // "segna questo punto …" is places; "prendi nota di questo" names nothing to save.
    private val LOOSE_SKIP = Regex(
        "^(?:(?:questo|questa|quello|quella|this|that|it)[\\s.!?]*$" +
            "|(?:questo\\s+(?:punto|posto)|qui|qua|dove|here|where|this\\s+(?:place|spot))\\b)", I,
    )

    private const val REMIND = "(?:ricordamelo|ricorda(?:\\w{0,2}|\\s)mi|promemoria|remind\\s+me|reminder)\\b"
    private val REMIND_HEAD = Regex(HEAD + REMIND, I)
    private val REMIND_STRIP = Regex("$HEAD$REMIND[\\s:,.]*(?:(?:di|che|to|that|about)\\s+|d['’]\\s*)?", I)
    private val LINKED = Regex("^\\s*[:,;]")
    private val REMIND_LINK = Regex("(?:(?:di|che|to|that|about)\\s+|d['’]\\s*)", I)
    private val REMIND_TAIL = Regex("(?:(?:^|[\\s,]+)(?:per\\s+favore|grazie|please|thanks|pawn))*[\\s.!?,]*$", I)
    // A question, not something to remember: "ricordami dove ho parcheggiato".
    private val REMIND_SKIP = Regex(
        "^(?:dove|cosa|come|quando|perch[\\p{L}]*|chi|quale|quanto|che\\s+(?:ore|giorno|cosa|tempo)|where|what|how|when|why|who|which)(?![\\p{L}\\d])", I,
    )

    private const val N_IT = "\\d+|un|una|uno|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|undici|dodici" +
        "|quindici|venti|trenta|quaranta|quarantacinque|cinquanta|mezz|qualche|alcun[ie]|poch[ie]|un\\s+paio\\s+di|un\\s+paio\\s+d"
    private const val H_IT = "\\d{1,2}(?:[:.]\\d{2})?|una|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|undici|dodici"
    private const val TOD_IT = "(?:alle\\s+(?:ore\\s+)?(?:$H_IT)|all['’]\\s*una|a\\s+mezzogiorno|a\\s+mezzanotte)" +
        "(?:\\s+e\\s+(?:mezza|un\\s+quarto|\\d{1,2}))?(?:\\s+(?:di|del|della)\\s+(?:mattina|pomeriggio|sera|notte))?"
    private const val DAY_IT = "(?:oggi|domani|dopodomani|stasera|stamattina|stamani|stanotte" +
        "|questa\\s+(?:sera|notte|mattina)|questo\\s+pomeriggio" +
        "|(?:luned|marted|mercoled|gioved|venerd)[iì](?:\\s+prossimo)?|sabato(?:\\s+prossimo)?|domenica(?:\\s+prossima)?" +
        "|la\\s+settimana\\s+prossima|il\\s+mese\\s+prossimo)(?:\\s+(?:mattina|pomeriggio|sera|notte))?"
    private const val REL_IT = "(?:tra|fra)\\s+(?:(?:(?:$N_IT)[\\s'’]*)?(?:second[oi]|minut[oi]|or[ae]|giorn[oi]|settiman[ae]|mes[ei])" +
        "(?:\\s+e\\s+(?:mezz[ao]|un\\s+quarto|\\d+(?:\\s+minuti)?))?|un\\s+quarto\\s+d['’\\s]\\s*ora|poco|un\\s+po['’]?)|pi[uù]\\s+tardi"
    private const val N_EN = "\\d+|a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen" +
        "|twenty|thirty|forty|forty[\\s-]five|fifty|a\\s+few|a\\s+couple\\s+of|a\\s+couple|few|several|half\\s+an"
    private const val H_EN = "\\d{1,2}(?::\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|noon|midnight"
    private const val TOD_EN = "at\\s+(?:$H_EN)(?:\\s*(?:am|pm|a\\.m\\.|p\\.m\\.|o['’]clock))?" +
        "(?:\\s+(?:in\\s+the\\s+(?:morning|afternoon|evening)|tonight))?"
    private const val DAY_EN = "(?:today|tomorrow|tonight|this\\s+(?:morning|afternoon|evening)" +
        "|(?:on\\s+|next\\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|next\\s+week)" +
        "(?:\\s+(?:morning|afternoon|evening|night))?"
    private const val REL_EN = "in\\s+(?:(?:$N_EN)\\s+)?(?:seconds?|minutes?|mins?|hours?|days?|weeks?|months?)(?:\\s+and\\s+a\\s+half)?|later(?:\\s+today)?"
    private const val WHEN = "(?:$DAY_IT)(?:\\s*,?\\s*$TOD_IT)?|$TOD_IT(?:\\s+(?:di\\s+)?$DAY_IT)?|$REL_IT" +
        "|(?:$DAY_EN)(?:\\s*,?\\s*$TOD_EN)?|$TOD_EN(?:\\s+$DAY_EN)?|$REL_EN"
    /** Not in the middle of a word, accents included. */
    private const val WORD_END = "(?![\\p{L}\\d_])"
    private val WHEN_START = Regex("(?:(?:per|for)\\s+)?(?<when>$WHEN)$WORD_END", I)
    private val WHEN_END = Regex("[\\s,]+(?<when>$WHEN)[\\s.!?]*$", I)
    private val WHEN_ANY = Regex("(?<![\\p{L}\\d_])(?<when>$WHEN)$WORD_END", I)
    private val CLOCK_OR_RELATIVE = Regex("\\b(?:alle|all['’]|tra|fra|in|at|later|pi[uù]\\s+tardi)(?![\\p{L}])", I)
}
