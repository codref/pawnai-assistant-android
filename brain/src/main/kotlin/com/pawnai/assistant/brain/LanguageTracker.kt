package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.sdk.Languages

/**
 * Picks each turn's language and holds the user's lock. Port of the Linux assistant's
 * `LanguageTracker`: in auto mode the language of the last turn sticks for [stickyMs], and the ASR
 * (or a text guess) must be confident to switch away from it: [detectMinProb] normally,
 * [floorMinProb] for short clips and while a conversation holds the floor. When the transcript is
 * given, its own words can veto a switch: an ASR label of "en" on "sei in grado di organizzarmi la
 * giornata" (seen from Parakeet at 0.60) keeps Italian.
 */
class LanguageTracker(
    allowed: List<Lang>,
    mode: String = LanguageControl.AUTO,
    private val detectMinProb: Double = 0.6,
    private val floorMinProb: Double = 0.85,
    private val stickyMs: Long = 120_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Enabled languages, default first. Never empty. */
    var allowed: List<Lang> = allowed.ifEmpty { listOf(Lang.IT) }
        set(value) {
            field = value.ifEmpty { listOf(Lang.IT) }
            if (mode != LanguageControl.AUTO && Lang.of(mode) !in field) mode = LanguageControl.AUTO
            if (current !in field) current = field.first()
        }

    var mode: String = normalizeMode(mode)
        private set
    var current: Lang = Lang.ofOrNull(this.mode) ?: this.allowed.first()
        private set
    private var at = Long.MIN_VALUE / 2

    /** Set by the app while a conversation holds the floor. */
    var inConversation: () -> Boolean = { false }

    var lastDetected: Lang? = null
        private set
    var lastProb: Double = 0.0
        private set
    var lastKept: Boolean = false
        private set

    val default: Lang get() = allowed.first()
    val multilingual: Boolean get() = allowed.size > 1

    private fun normalizeMode(m: String): String {
        if (m.trim().lowercase() == LanguageControl.AUTO) return LanguageControl.AUTO
        val l = Lang.ofOrNull(m) ?: return LanguageControl.AUTO
        return if (l in allowed) l.code else LanguageControl.AUTO
    }

    /** "auto" or an allowed code. False when [m] is not allowed. */
    fun setMode(m: String): Boolean {
        val code = if (m.trim().lowercase() == LanguageControl.AUTO) LanguageControl.AUTO else Lang.ofOrNull(m)?.code
        if (code == null || (code != LanguageControl.AUTO && Lang.of(code) !in allowed)) return false
        mode = code
        if (code != LanguageControl.AUTO) { current = Lang.of(code); at = now() }
        return true
    }

    /** The language to expect for the next turn. */
    fun prior(): Lang {
        if (mode != LanguageControl.AUTO) return Lang.of(mode)
        if (now() - at <= stickyMs) return current
        return default
    }

    /** (forced language, candidates). Forced null + no candidates = free autodetect. */
    fun asrPlan(): Pair<Lang?, List<Lang>> = when {
        mode != LanguageControl.AUTO -> Lang.of(mode) to emptyList()
        allowed.size == 1 -> allowed.first() to emptyList()
        else -> null to allowed
    }

    fun threshold(short: Boolean = false): Double =
        if (short || inConversation()) maxOf(detectMinProb, floorMinProb) else detectMinProb

    /**
     * Make [detected] (from the ASR or a text guess, with its confidence) the turn's language and
     * return the one used: switching away from the prior needs [threshold].
     */
    fun commit(detected: Lang?, prob: Double = 1.0, short: Boolean = false, text: String? = null): Lang {
        val prior = prior()
        lastDetected = detected; lastProb = prob
        val turn = when {
            mode != LanguageControl.AUTO -> Lang.of(mode)
            detected == null || detected !in allowed -> prior
            detected != prior && prob < threshold(short) -> prior
            detected != prior && text != null && wordsSay(text) == prior -> prior
            else -> detected
        }
        lastKept = detected != null && turn != detected
        current = turn
        at = now()
        return turn
    }

    /** The language [text]'s function words clearly belong to, or null when they don't say. */
    private fun wordsSay(text: String): Lang? {
        val (code, share) = Languages.guessFromText(text, allowed.map { it.code })
        return if (code != null && share >= TEXT_VETO_SHARE) Lang.ofOrNull(code) else null
    }

    private companion object {
        /** Share of the function-word hits the text guess needs to overrule the ASR's label. */
        const val TEXT_VETO_SHARE = 0.75
    }
}
