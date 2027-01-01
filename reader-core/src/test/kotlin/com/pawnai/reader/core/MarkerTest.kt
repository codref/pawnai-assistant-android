package com.pawnai.reader.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class MarkerTest {
    // Two paragraphs, 20 chars per line, 10 dp per char, lines 24 dp apart; the margin starts at 260.
    private val article = Article.parse("One two three four five six seven eight nine ten.\n\nEleven twelve thirteen fourteen fifteen sixteen.")
    private val lines = buildList {
        var y = 0f
        article.blocks.forEachIndexed { b, block ->
            for (at in block.text.indices step 20) {
                val end = minOf(at + 20, block.text.length)
                add(PageLine(b, at, end, Box(40f, y, 40f + (end - at) * 10f, y + 24f), y + 18f) { x -> at + ((x - 40f) / 10f).toInt() })
                y += 24f
            }
        }
    }
    private var clock = 0L
    private var ids = 0
    private val marker = Marker(article, "item", { clock }, { "n${++ids}" })
    private val marks = linkedMapOf<String, Annotation>()

    private fun scene() = Scene(lines, Box(40f, 0f, 240f, 144f), 260f, 180f, marks.values.map { a ->
        val at = Anchoring.locate(article.text, a.anchor!!)!!
        val on = lines.filter { l -> !article.blocks[l.block].toDisplay(at.start, at.end).let { r -> r.isEmpty() || r.last < l.start || r.first >= l.end } }
        val top = on.first().box.top
        Placed(a, top, on.map { it.box }, a.ink?.let { k -> if (k.slip) Box(260f, top, 440f, top + 20f) else k.box!!.let { Box(it.left + 260f, it.top + top, it.right + 260f, it.bottom + top) } }, starts = true)
    })
    private fun apply(e: Edit?) { when (e) { is Edit.Put -> marks[e.annotation.id] = e.annotation; is Edit.Drop -> marks.remove(e.id); null -> Unit } }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float) = Stroke(FloatArray(33) { val t = (it / 3) / 10f; when (it % 3) { 0 -> x0 + (x1 - x0) * t; 1 -> y0 + (y1 - y0) * t; else -> .5f } })
    private fun draw(x0: Float, y0: Float, x1: Float, y1: Float) = apply(marker.stroke(line(x0, y0, x1, y1), scene()))
    private fun back() = marker.undo().forEach(::apply)
    private val quotes get() = marks.values.map { it.anchor!!.exact }

    @Test fun `two underlines over a line break are one highlight`() {
        draw(125f, 20f, 238f, 20f); clock += 1000
        draw(42f, 44f, 160f, 44f)
        assertThat(quotes).containsExactly("three four five six seven")
        clock += 60_000
        draw(42f, 116f, 110f, 116f)
        assertThat(marks).hasSize(2)
    }

    @Test fun `a note joins the highlight beside it, and grows while written`() {
        draw(85f, 20f, 160f, 20f)
        draw(280f, 5f, 290f, 25f); clock += 300
        draw(300f, 5f, 310f, 60f); clock += 300
        draw(262f, 30f, 263f, 70f) // would be a bar if nothing was being written
        assertThat(marks).hasSize(1)
        val a = marks.values.single()
        assertThat(a.color to a.ink!!.strokes.size).isEqualTo(Annotation.HIGHLIGHT to 3)
        assertThat(a.ink!!.strokes[0].x(0) to a.ink!!.strokes[0].y(0)).isEqualTo(20f to 5f)
    }

    @Test fun `a note elsewhere is tied to its line, and a later one is separate`() {
        draw(280f, 76f, 290f, 90f); clock += 10_000
        draw(280f, 130f, 290f, 143f)
        assertThat(marks).hasSize(2)
        assertThat(marks.values.first().let { it.anchor!!.exact to it.color }).isEqualTo("Eleven twelve thirte" to Annotation.NOTE)
        assertThat(marks.values.first().ink!!.strokes[0].y(0)).isEqualTo(4f)
    }

    @Test fun `the eraser takes strokes, then the note`() {
        draw(280f, 76f, 290f, 90f); draw(310f, 76f, 320f, 90f)
        marker.erase(line(275f, 82f, 295f, 84f), scene()).forEach(::apply)
        assertThat(marks.values.single().ink!!.strokes).hasSize(1)
        marker.erase(line(305f, 82f, 325f, 84f), scene()).forEach(::apply)
        assertThat(marks).isEmpty()
        back(); back()
        assertThat(marks.values.single().ink!!.strokes).hasSize(2)
        back(); back()
        assertThat(marks).isEmpty()
        assertThat(marker.undo()).isEmpty()
    }

    @Test fun `rubbing a highlight removes it but never its note`() {
        draw(85f, 20f, 160f, 20f)
        marker.erase(line(90f, 12f, 150f, 12f), scene()).forEach(::apply)
        assertThat(marks).isEmpty()
        draw(85f, 20f, 160f, 20f); draw(280f, 5f, 290f, 25f)
        marker.erase(line(90f, 12f, 150f, 12f), scene()).forEach(::apply)
        assertThat(marks.values.single().noteOnly).isTrue()
    }

    @Test fun `ink is gone while the eraser still moves, and one go is one undo`() {
        draw(280f, 76f, 290f, 90f); draw(310f, 76f, 320f, 90f)
        val before = marks.values.single()
        val go = marker.Sweep(scene())
        assertThat(go.over(line(262f, 82f, 270f, 82f))).isNull()
        assertThat(go.edits).isEmpty()
        // The parts share their end points: a fast eraser jumps over no stroke.
        assertThat(go.over(Stroke(floatArrayOf(270f, 82f, .5f, 296f, 83f, .5f)))).isEqualTo(scene().marks.single().let { m -> m.words.fold(m.ink!!, Box::join) })
        assertThat((go.edits.single() as Edit.Put).annotation.ink!!.strokes).hasSize(1)
        assertThat(go.over(Stroke(floatArrayOf(296f, 83f, .5f, 297f, 83f, .5f)))).isNull()
        assertThat(go.over(Stroke(floatArrayOf(297f, 83f, .5f, 325f, 84f, .5f)))).isNotNull()
        assertThat(go.edits).containsExactly(Edit.Drop(before.id))
        go.done().forEach(::apply)
        assertThat(marks).isEmpty()
        back()
        assertThat(marks.values.single()).isEqualTo(before)
    }

    @Test fun `piece by piece the eraser takes what it takes in one go`() {
        for (i in 0 until 9) draw(270f + i * 15, 76f, 276f + i * 15, 92f)
        val way = Stroke(FloatArray(120) { val k = it / 3; when (it % 3) { 0 -> 264f + k * 2.6f; 1 -> 84f + 14f * kotlin.math.sin(k * .5f); else -> .5f } })
        val whole = marker.Sweep(scene()).also { it.over(way) }.edits
        val parts = marker.Sweep(scene())
        var at = 0
        while (at < way.size - 1) { val to = minOf(at + 3, way.size - 1); parts.over(Stroke(way.points.copyOfRange(at * 3, to * 3 + 3))); at = to }
        assertThat(whole).isNotEmpty
        assertThat(parts.edits).isEqualTo(whole)
    }

    @Test fun `a note is one thought however long the pause, and belongs to the lines beside it`() {
        draw(280f, 2f, 290f, 20f); clock += 60_000
        assertThat(quotes).containsExactly("One two three four f")
        draw(280f, 34f, 290f, 46f); clock += 60_000
        draw(300f, 60f, 310f, 70f)
        assertThat(marks).hasSize(1)
        assertThat(quotes.single()).isEqualTo("One two three four five six seven eight nine ten.")
        // The user says otherwise: from then on it stays so.
        apply(marker.setCover(marks.values.single(), 1, scene()))
        assertThat(quotes).containsExactly("One two three four f")
        draw(320f, 60f, 330f, 70f)
        assertThat(quotes).containsExactly("One two three four f")
        apply(marker.setCover(marks.values.single(), 99, scene()))
        assertThat(quotes.single()).startsWith("One two").endsWith("sixteen.")
    }

    @Test fun `first line only`() {
        marker.wide = false
        draw(280f, 2f, 290f, 20f); draw(280f, 34f, 290f, 70f)
        assertThat(quotes).containsExactly("One two three four f")
    }

    @Test fun `every line can have its own post-it`() {
        val ink = listOf(line(20f, 20f, 200f, 60f))
        for (l in lines) { val a = marker.on(l, scene())!!; apply(marker.slip(a, ink, null)) }
        assertThat(marks).hasSize(lines.size)
        assertThat(marks.values).allMatch { it.ink!!.slip && it.noteOnly }
        // Opened again it is the same note, and the page's eraser leaves it alone.
        val a = marker.on(lines[1], scene())!!
        assertThat(marks).containsKey(a.id)
        assertThat(marker.erase(line(262f, 30f, 430f, 40f), scene())).isEmpty()
        apply(marker.slip(a, emptyList(), a))
        assertThat(marks).hasSize(lines.size - 1).doesNotContainKey(a.id)
        back()
        assertThat(marks[a.id]).isEqualTo(a)
        assertThat(marker.slip(marker.on(lines[1], scene())!!.copy(id = "new"), emptyList(), null)).isNull()
    }

    @Test fun `a margin note goes on, on a post-it, and a highlight can have one`() {
        draw(280f, 26f, 290f, 40f)
        val a = marker.on(lines[1], scene())!!
        assertThat(marker.slip(a).single().let { it.x(0) to it.y(0) }).isEqualTo(16f to 16f)
        apply(marker.slip(a, marker.slip(a) + line(100f, 100f, 300f, 120f), a))
        assertThat(marks.values.single().ink!!.let { it.slip to it.strokes.size }).isEqualTo(true to 2)
        // The server hands back what it got: still a post-it.
        assertThat(Ink.of(marks.values.single().ink!!.toJson())!!.slip).isTrue()
        draw(42f, 92f, 160f, 92f)
        assertThat(marker.on(lines[3], scene())!!.color).isEqualTo(Annotation.HIGHLIGHT)
    }

    @Test fun `two notes become one, and one undo parts them again`() {
        draw(280f, 2f, 290f, 20f); clock += 60_000
        draw(280f, 76f, 290f, 90f)
        assertThat(marks).hasSize(2)
        val (a, b) = marks.values.toList()
        assertThat(marker.above(b, scene())).isEqualTo(a)
        assertThat(marker.above(a, scene())).isNull()
        marker.join(a, b, scene()).forEach(::apply)
        val one = marks.values.single()
        assertThat(one.ink!!.strokes.map { it.y(0) }).containsExactly(2f, 76f)
        assertThat(one.anchor!!.exact).startsWith("One two").endsWith("thirte")
        back()
        assertThat(marks.values).containsExactlyInAnyOrder(a, b)
        // Nothing read yet is lost: a post-it takes the other note below its own ink, and Pawn reads it all again.
        val c = a.copy(ink = Ink(Ink.SLIP, listOf(line(20f, 20f, 60f, 90f))), body = "read", inkState = "done")
        marks[a.id] = c
        val all = (marker.join(c, b, scene()).first() as Edit.Put).annotation
        assertThat(all.ink!!.strokes[1].box.top).isGreaterThan(90f)
        assertThat(all.inkState to all.body).isEqualTo("pending" to "")
    }

    @Test fun `one go of the eraser over two notes is one undo`() {
        draw(280f, 2f, 290f, 20f); clock += 60_000
        draw(280f, 76f, 290f, 90f)
        marker.erase(line(285f, 0f, 285f, 95f), scene()).forEach(::apply)
        assertThat(marks).isEmpty()
        back()
        assertThat(marks).hasSize(2)
    }

    @Test fun `write only takes every line as ink`() {
        apply(marker.stroke(line(85f, 20f, 160f, 20f), scene(), writeOnly = true))
        assertThat(marks.values.single().ink).isNotNull()
    }
}
