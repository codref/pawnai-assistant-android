package com.pawnai.reader.core

import kotlin.math.sin
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class InkTest {
    // Ten lines of 40 chars, 10 dp per char, 24 dp apart; text 40..440, margin to its right.
    private val lines = List(10) { i -> PageLine(0, i * 40, i * 40 + 40, Box(40f, i * 24f, 440f, i * 24f + 24f), i * 24f + 18f) { x -> i * 40 + ((x - 40f) / 10f).toInt().coerceIn(0, 40) } }
    private val read = Recognizer(lines, Box(40f, 0f, 440f, 240f), marginRight = true)

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, wobble: Float = 0f) = Stroke(
        FloatArray(63) { i -> val t = (i / 3) / 20f; when (i % 3) { 0 -> x0 + (x1 - x0) * t; 1 -> y0 + (y1 - y0) * t + wobble * sin(t * 12); else -> 0.5f } },
    )

    @Test fun `underlining picks the words above it`() {
        val m = read.read(line(90f, 44f, 200f, 46f, 1.5f)) as Mark.Highlight
        assertThat(m.first).isSameAs(lines[1])
        assertThat(m.from to m.to).isEqualTo(45 to 56)
    }

    @Test fun `a line through the words means the same line`() {
        assertThat((read.read(line(90f, 38f, 200f, 38f)) as Mark.Highlight).first).isSameAs(lines[1])
    }

    @Test fun `a bar at the edge takes the lines beside it`() {
        val m = read.read(line(450f, 50f, 452f, 118f)) as Mark.Highlight
        assertThat(m.first to m.last).isEqualTo(lines[2] to lines[4])
        assertThat(m.from to m.to).isEqualTo(80 to 200)
    }

    @Test fun `handwriting stays handwriting`() {
        val notes = listOf(
            line(500f, 50f, 505f, 70f), // an "l" in the margin
            line(500f, 50f, 560f, 52f), // a dash in the margin
            line(450f, 50f, 451f, 66f), // short: a "1" at the edge
            line(100f, 30f, 180f, 90f), // a slanted line over the text
            line(100f, 40f, 106f, 41f), // a dot
            Stroke(FloatArray(90) { i -> val t = (i / 3) * 0.7f; when (i % 3) { 0 -> 100 + i / 2f; 1 -> 40 + 4 * sin(t * 3); else -> .5f } }), // a scribble
        )
        for (s in notes) assertThat(read.read(s)).isInstanceOf(Mark.Writing::class.java)
        assertThat((read.read(notes[0]) as Mark.Writing).line).isSameAs(lines[2])
    }

    @Test fun `while a note is being written nothing is a mark`() {
        assertThat(read.read(line(450f, 50f, 452f, 118f), writing = true)).isInstanceOf(Mark.Writing::class.java)
    }

    @Test fun `marks grow to whole words`() {
        val t = "The quick brown fox"
        fun w(s: Int, e: Int) = Passage.words(t, s, e).let { t.substring(it.first, it.second) }
        assertThat(w(5, 14)).isEqualTo("quick brown")
        assertThat(w(8, 15)).isEqualTo("brown") // only the end of "quick" was touched
        assertThat(w(4, 11)).isEqualTo("quick")
        assertThat(w(5, 7)).isEqualTo("quick")
        assertThat(w(3, 9)).isEqualTo("quick")
    }

    @Test fun `ink survives the trip to the server`() {
        val ink = Ink(180f, listOf(line(-3.456f, -10f, 20f, 30f)))
        val back = Ink.of(ink.toJson())!!
        assertThat(back.width).isEqualTo(180f)
        assertThat(back.strokes[0].x(0)).isEqualTo(-3.46f)
        assertThat(Ink.of(null)).isNull()
        assertThat(Ink(1f, emptyList()).toJson()).isNull()
    }

    @Test fun `the eraser reaches a stroke, not its box`() {
        val s = line(0f, 0f, 100f, 100f)
        assertThat(s.near(50f, 53f, 5f)).isTrue()
        assertThat(s.near(90f, 10f, 5f)).isFalse()
    }
}
