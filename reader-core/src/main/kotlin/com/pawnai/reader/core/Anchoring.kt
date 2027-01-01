package com.pawnai.reader.core

import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.str
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * A quote with some text around it, and where it was. The portal's own selector
 * (portal/src/lib/anchoring.ts): both sides must find the same words, which the golden cases in
 * contracts/reader/anchors.json check.
 */
data class TextAnchor(
    val exact: String, val prefix: String, val suffix: String, val start: Int, val end: Int,
    /** In a book: the part [start] and [end] count from, and its name for people. */
    val part: Int? = null, val label: String = "",
    /** Ink on a printed page: the page (from 0) and the point, in the page's own units, it is drawn from. */
    val pdfPage: Int? = null, val pdfX: Float = 0f, val pdfY: Float = 0f,
) {
    fun toJson() = JsonObject(
        buildMap {
            put("exact", JsonPrimitive(exact)); put("prefix", JsonPrimitive(prefix)); put("suffix", JsonPrimitive(suffix))
            put("start", JsonPrimitive(start)); put("end", JsonPrimitive(end))
            part?.let { put("part", JsonPrimitive(it)) }
            if (label.isNotEmpty()) put("label", JsonPrimitive(label))
            pdfPage?.let { put("pdf_page", JsonPrimitive(it)); put("pdf_at", JsonArray(listOf(JsonPrimitive(pdfX), JsonPrimitive(pdfY)))) }
        },
    )

    /** The words alone, when the ink on the printed page is gone. */
    fun wordsOnly(): TextAnchor = if (pdfPage == null) this else copy(pdfPage = null, pdfX = 0f, pdfY = 0f)

    companion object {
        const val CONTEXT = 32

        fun of(o: JsonObject?): TextAnchor? {
            val page = o?.int("pdf_page")
            // A scan has no words: the page alone says where.
            val exact = o?.str("exact") ?: if (page != null) "" else return null
            val at = (o["pdf_at"] as? JsonArray)?.map { it.jsonPrimitive.floatOrNull ?: 0f }.orEmpty()
            return TextAnchor(
                exact, o.str("prefix").orEmpty(), o.str("suffix").orEmpty(), o.int("start") ?: 0, o.int("end") ?: 0,
                o.int("part"), o.str("label").orEmpty(), page, at.getOrElse(0) { 0f }, at.getOrElse(1) { 0f },
            )
        }

        /** Anchor on [start, end) of [text], without blanks at the ends; null when nothing is left. */
        fun at(text: String, start: Int, end: Int): TextAnchor? {
            var s = start.coerceIn(0, text.length)
            var e = end.coerceIn(s, text.length)
            while (s < e && isSpace(text[s])) s++
            while (e > s && isSpace(text[e - 1])) e--
            if (s == e) return null
            return TextAnchor(text.substring(s, e), text.substring(max(0, s - CONTEXT), s), text.substring(e, min(text.length, e + CONTEXT)), s, e)
        }
    }
}

enum class How { EXACT, NORMALIZED, CONTEXT, HINT }

data class Located(val start: Int, val end: Int, val how: How)

/** JavaScript's `\s`, which is not Kotlin's isWhitespace. */
fun isSpace(c: Char): Boolean = when (c) {
    ' ', '\t', '\n', '\u000B', '\u000C', '\r', '\u00A0', '\u1680', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000', '\uFEFF' -> true
    else -> c in '\u2000'..'\u200A'
}

/** [raw] with each run of blanks as one space, and the raw index of every char kept. */
class Normalized(raw: String) {
    val text: String
    val map: IntArray

    init {
        val out = StringBuilder(raw.length)
        val at = IntArray(raw.length)
        var inSpace = false
        raw.forEachIndexed { i, c ->
            val space = isSpace(c)
            if (!(space && inSpace)) {
                at[out.length] = i
                out.append(if (space) ' ' else c)
            }
            inSpace = space
        }
        text = out.toString()
        map = at.copyOf(out.length)
    }
}

object Anchoring {
    private const val CONTEXT_PROBE = 16
    private const val HINT_PROBE = 8

    /** Where [a] sits in [text] now, or null: the passage is gone. */
    fun locate(text: String, a: TextAnchor): Located? {
        if (a.exact.all(::isSpace)) return null

        val hits = occurrences(text, a.exact)
        if (hits.isNotEmpty()) {
            val p = best(text, a.exact.length, a.prefix, a.suffix, a.start, hits)
            return Located(p, p + a.exact.length, How.EXACT)
        }

        val norm = Normalized(text)
        val quote = Normalized(a.exact).text.trim(' ')
        val nHits = occurrences(norm.text, quote)
        if (nHits.isNotEmpty()) {
            val hint = norm.map.indexOfFirst { it >= a.start }.coerceAtLeast(0)
            val p = best(norm.text, quote.length, Normalized(a.prefix).text, Normalized(a.suffix).text, hint, nHits)
            return Located(norm.map[p], norm.map[p + quote.length - 1] + 1, How.NORMALIZED)
        }

        val pre = a.prefix.takeLast(CONTEXT_PROBE)
        val suf = a.suffix.take(CONTEXT_PROBE)
        if (solid(pre) >= 4 && solid(suf) >= 4) {
            val maxGap = max(3 * a.exact.length, 16)
            val found = occurrences(text, pre).mapNotNull { p ->
                val s = p + pre.length
                val e = text.indexOf(suf, s)
                if (e <= s || e - s > maxGap || text.substring(s, e).all(::isSpace)) null else Located(s, e, How.CONTEXT)
            }.minByOrNull { abs(it.start - a.start) }
            if (found != null) return found
        }

        if (a.end > a.start && a.start >= 0 && a.end <= text.length) {
            val tail = a.prefix.takeLast(HINT_PROBE)
            val head = a.suffix.take(HINT_PROBE)
            val before = solid(tail) > 0 && text.substring(max(0, a.start - tail.length), a.start) == tail
            val after = solid(head) > 0 && text.startsWith(head, a.end)
            if (before || after) return Located(a.start, a.end, How.HINT)
        }
        return null
    }

    private fun solid(s: String) = s.dropWhile(::isSpace).dropLastWhile(::isSpace).length

    private fun occurrences(hay: String, needle: String): List<Int> {
        if (needle.isEmpty()) return emptyList()
        return generateSequence(hay.indexOf(needle)) { hay.indexOf(needle, it + 1) }.takeWhile { it >= 0 }.toList()
    }

    /** The occurrence whose surroundings match best; the old position only breaks ties. */
    private fun best(text: String, len: Int, prefix: String, suffix: String, hint: Int, at: List<Int>): Int = at.maxByOrNull { p ->
        val before = text.substring(max(0, p - prefix.length), p)
        val after = text.substring(p + len, min(text.length, p + len + suffix.length))
        commonTail(before, prefix) + commonHead(after, suffix) - min(1.0, abs(p - hint) / (text.length + 1.0)) * 0.5
    } ?: at.first()

    private fun commonTail(a: String, b: String): Int {
        var n = 0
        while (n < a.length && n < b.length && a[a.length - 1 - n] == b[b.length - 1 - n]) n++
        return n
    }

    private fun commonHead(a: String, b: String): Int {
        var n = 0
        while (n < a.length && n < b.length && a[n] == b[n]) n++
        return n
    }
}
