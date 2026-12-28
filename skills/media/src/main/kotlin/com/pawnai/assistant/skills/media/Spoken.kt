package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.Text

/** Finds what the user meant among names they said aloud. */
object Spoken {
    /** The index of the name closest to [said]; null when none is close. */
    fun closest(said: String, names: List<String>): Int? {
        val want = Text.normalize(said)
        if (want.isEmpty()) return null
        val known = names.map(Text::normalize)
        known.indexOf(want).takeIf { it >= 0 }?.let { return it }
        val words = want.split(' ')
        known.withIndex().filter { (_, n) -> n.isNotEmpty() && (words.all { it in n.split(' ') } || " $want ".contains(" $n ")) }.minByOrNull { it.value.length }?.let { return it.index }
        return known.withIndex().map { it.index to Text.similarity(want, it.value) }.filter { it.second >= CLOSE }.maxByOrNull { it.second }?.first
    }

    private const val CLOSE = 0.75
}
