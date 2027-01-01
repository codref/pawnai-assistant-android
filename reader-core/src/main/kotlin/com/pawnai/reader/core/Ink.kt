package com.pawnai.reader.core

import com.pawnai.assistant.sdk.num
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val midY get() = (top + bottom) / 2

    fun grown(by: Float) = Box(left - by, top - by, right + by, bottom + by)
    fun touches(o: Box) = left <= o.right && o.left <= right && top <= o.bottom && o.top <= bottom
    fun join(o: Box) = Box(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))
}

/** One pen stroke: x, y and pressure (0-1) per point, in dp. */
class Stroke(val points: FloatArray) {
    init {
        require(points.isNotEmpty() && points.size % 3 == 0) { "x, y, pressure per point" }
    }

    val size get() = points.size / 3
    fun x(i: Int) = points[i * 3]
    fun y(i: Int) = points[i * 3 + 1]
    fun p(i: Int) = points[i * 3 + 2]

    val box: Box by lazy {
        var b = Box(x(0), y(0), x(0), y(0))
        for (i in 1 until size) b = b.join(Box(x(i), y(i), x(i), y(i)))
        b
    }
    val length: Float by lazy { (1 until size).fold(0f) { n, i -> n + hypot(x(i) - x(i - 1), y(i) - y(i - 1)) } }

    fun moved(dx: Float, dy: Float) = Stroke(FloatArray(points.size) { points[it] + when (it % 3) { 0 -> dx; 1 -> dy; else -> 0f } })

    fun scaled(k: Float) = if (k == 1f) this else Stroke(FloatArray(points.size) { if (it % 3 == 2) points[it] else points[it] * k })

    /** True when ([px], [py]) is within [reach] of the line. */
    fun near(px: Float, py: Float, reach: Float): Boolean {
        if (!box.grown(reach).touches(Box(px, py, px, py))) return false
        if (size == 1) return hypot(px - x(0), py - y(0)) <= reach
        return (1 until size).any { i ->
            val dx = x(i) - x(i - 1)
            val dy = y(i) - y(i - 1)
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0f) 0f else (((px - x(i - 1)) * dx + (py - y(i - 1)) * dy) / len2).coerceIn(0f, 1f)
            hypot(px - (x(i - 1) + t * dx), py - (y(i - 1) + t * dy)) <= reach
        }
    }

    /** True when the eraser's [way] comes within [reach] of this stroke. */
    fun crossed(way: Stroke, reach: Float): Boolean = box.grown(reach).touches(way.box) &&
        ((0 until way.size).any { near(way.x(it), way.y(it), reach) } || (0 until size step 3).any { way.near(x(it), y(it), reach) })
}

/**
 * The handwriting of one note. Positions are relative to the passage it belongs to: x from the left edge of
 * the writing margin, y from the top of the passage's first line. A bigger text size moves the passage, and the
 * note goes with it. [width] is the margin's width when it was written.
 *
 * A post-it has its own canvas, [SLIP] wide, and its strokes are measured from that canvas's corner. No margin is
 * that wide, so the width alone tells the two apart, here and on a server that knows nothing of post-its.
 */
data class Ink(val width: Float, val strokes: List<Stroke>) {
    val box: Box? by lazy { strokes.map { it.box }.reduceOrNull(Box::join) }
    val slip: Boolean get() = width >= SLIP_FROM

    /** The server's shape: `{w, h, strokes: [[x, y, p, …]]}`. */
    fun toJson(): JsonObject? = box?.let { b ->
        JsonObject(
            mapOf(
                "w" to num(max(width, 1f)), "h" to num(max(b.height, 1f)),
                "strokes" to JsonArray(strokes.map { s -> JsonArray(s.points.map(::num)) }),
            ),
        )
    }

    companion object {
        const val SLIP = 480f
        private const val SLIP_FROM = 400f

        private fun num(v: Float) = JsonPrimitive((v * 100).roundToInt() / 100.0)

        fun of(o: JsonObject?): Ink? {
            val raw = o?.get("strokes") as? JsonArray ?: return null
            val strokes = raw.mapNotNull { s ->
                val v = (s as? JsonArray)?.map { (it as? JsonPrimitive)?.content?.toFloatOrNull() ?: return@mapNotNull null }
                v?.takeIf { it.isNotEmpty() && it.size % 3 == 0 }?.let { Stroke(it.toFloatArray()) }
            }
            return Ink(o.num("w")?.toFloat() ?: 0f, strokes).takeIf { strokes.isNotEmpty() }
        }
    }
}

/** A text line on the visible page, in dp. [charAt] gives the display char of [block] under an x position. */
class PageLine(
    val block: Int, val start: Int, val end: Int, val box: Box, val baseline: Float,
    val charAt: (Float) -> Int,
)

/** What a pen stroke on the page means. */
sealed interface Mark {
    /** Highlight display chars [from] .. [to] (line and char of each end). */
    data class Highlight(val first: PageLine, val from: Int, val last: PageLine, val to: Int) : Mark
    /** Anything else: handwriting, tied to [line]'s passage. */
    data class Writing(val line: PageLine?) : Mark
}

/**
 * Tells marks from handwriting by shape and place:
 * a flat stroke along a text line highlights those words; a tall one at the text's edge highlights those lines;
 * everything else is a note. All limits are in dp, so they hold on any panel.
 */
class Recognizer(
    private val lines: List<PageLine>, private val text: Box, /** The margin is right of the text. */ private val marginRight: Boolean,
    /** A page as it was printed: there may be columns, each with edges of its own. */ private val printed: Boolean = false,
) {

    fun read(s: Stroke, writing: Boolean = false): Mark {
        if (!writing) underline(s)?.let { return it }
        if (!writing) bar(s)?.let { return it }
        return Mark.Writing(nearest(s.box.midY, (s.box.left + s.box.right) / 2))
    }

    private fun underline(s: Stroke): Mark.Highlight? {
        val b = s.box
        val inText = min(b.right, text.right) - max(b.left, text.left)
        if (b.width < 18f || inText < b.width * 0.8f) return null
        if (b.height > max(9f, b.width * 0.12f) || s.length > b.width * 1.5f) return null
        val y = (0 until s.size).map(s::y).sorted()[s.size / 2]
        // Under the baseline, or through the words: both mean this line.
        val line = lines.filter { y >= it.box.top + it.box.height * 0.25f && y <= it.box.bottom + it.box.height * 0.45f && it.box.right > b.left && it.box.left < b.right }
            .minByOrNull { abs(y - (it.baseline + 2f)) } ?: return null
        val from = line.charAt(b.left).coerceIn(line.start, line.end)
        val to = line.charAt(b.right).coerceIn(from, line.end)
        return if (to > from) Mark.Highlight(line, from, line, to) else null
    }

    private fun bar(s: Stroke): Mark.Highlight? {
        val b = s.box
        val edge = if (marginRight) text.right else text.left
        if (b.height < 22f || b.width > max(7f, b.height * 0.18f) || s.length > b.height * 1.4f) return null
        val x = (b.left + b.right) / 2
        if (!printed && abs(x - edge) > 26f) return null
        val hit = lines.filter { it.box.midY in b.top..b.bottom && (!printed || abs(x - it.box.left) < 16f || abs(x - it.box.right) < 16f) }
        if (hit.isEmpty() || b.height < hit.first().box.height * (if (printed) 1.8f else 1.1f)) return null
        return Mark.Highlight(hit.first(), hit.first().start, hit.last(), hit.last().end)
    }

    /** The line at this height; of two beside each other, the one closer to [x]. */
    fun nearest(y: Float, x: Float): PageLine? = lines.minWithOrNull(
        compareBy<PageLine> { if (y in it.box.top..it.box.bottom) 0f else min(abs(y - it.box.top), abs(y - it.box.bottom)) }.thenBy { max(0f, max(it.box.left - x, x - it.box.right)) },
    )
}

object Passage {
    /** Grows [start, end) of [text] to whole words, unless only a sliver of a word was touched. */
    fun words(text: String, start: Int, end: Int): Pair<Int, Int> {
        var s = start.coerceIn(0, text.length)
        var e = end.coerceIn(s, text.length)
        val midS = s > 0 && s < text.length && !isSpace(text[s - 1]) && !isSpace(text[s])
        val midE = e > 0 && e < text.length && !isSpace(text[e - 1]) && !isSpace(text[e])
        if (midS) {
            val ws = wordStart(text, s); val we = wordEnd(text, s)
            s = if (we - s >= (we - ws) * 0.35f || we >= e) ws else we
        }
        if (midE) {
            val ws = wordStart(text, e); val we = wordEnd(text, e)
            e = if (e - ws >= (we - ws) * 0.35f || ws <= s) we else ws
        }
        while (s < e && isSpace(text[s])) s++
        while (e > s && isSpace(text[e - 1])) e--
        return s to e
    }

    /** The start of a block's text, long enough to find it again: what a margin note is tied to. */
    fun opening(text: String, start: Int, end: Int, max: Int = 160): Pair<Int, Int> {
        if (end - start <= max) return start to end
        var e = start + max
        while (e > start + max / 2 && !isSpace(text[e])) e--
        return start to e
    }

    private fun wordStart(t: String, at: Int): Int { var i = at; while (i > 0 && !isSpace(t[i - 1])) i--; return i }
    private fun wordEnd(t: String, at: Int): Int { var i = at; while (i < t.length && !isSpace(t[i])) i++; return i }
}
