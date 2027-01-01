package com.pawnai.reader.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** The pen on a printed page: two columns of 20 chars a line, 2 dp per point, the page's corner at (10, 20). */
class PrintedMarkerTest {
    private val article = Article.parse("One two three four five six seven eight nine ten.\n\nEleven twelve thirteen fourteen fifteen sixteen.")
    private val lines = article.blocks.flatMapIndexed { b, block ->
        val x = 40f + b * 240f
        block.text.indices.step(20).mapIndexed { n, at ->
            val end = minOf(at + 20, block.text.length)
            PageLine(b, at, end, Box(x, 40f + n * 16f, x + (end - at) * 10f, 56f + n * 16f), 52f + n * 16f) { p -> at + ((p - x) / 10f).toInt().coerceIn(0, end - at) }
        }
    }
    private val printed = Printed(7, 10f, 20f, 2f)
    private var ids = 0
    private var clock = 0L
    private val marker = Marker(article, "book:x", { clock }, { "n${++ids}" }).apply { place = { it.copy(part = 3, label = "Low water") } }
    private val marks = linkedMapOf<String, Annotation>()

    private fun scene(on: List<PageLine> = lines) = Scene(on, Box(40f, 40f, 480f, 104f), 560f, 100f, marks.values.map { a ->
        val at = a.anchor?.let { Anchoring.locate(article.text, it) }
        val words = if (at == null) emptyList() else on.filter { l -> !article.blocks[l.block].toDisplay(at.start, at.end).let { r -> r.isEmpty() || r.last < l.start || r.first >= l.end } }.map { it.box }
        val top = words.firstOrNull()?.top ?: 0f
        Placed(a, top, words, a.ink?.box?.takeIf { a.printed }?.let { Scene.origin(printed, 560f, a, top).box(it) }, starts = true)
    }, printed)
    private fun apply(e: Edit?) { when (e) { is Edit.Put -> marks[e.annotation.id] = e.annotation; is Edit.Drop -> marks.remove(e.id); null -> Unit } }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float) = Stroke(FloatArray(33) { val t = (it / 3) / 10f; when (it % 3) { 0 -> x0 + (x1 - x0) * t; 1 -> y0 + (y1 - y0) * t; else -> .5f } })
    private fun draw(x0: Float, y0: Float, x1: Float, y1: Float, on: List<PageLine> = lines) = apply(marker.stroke(line(x0, y0, x1, y1), scene(on)))

    @Test fun `ink stays where it was written, in the page's own units`() {
        draw(500f, 44f, 510f, 60f); clock += 300
        draw(512f, 44f, 520f, 70f)
        val a = marks.values.single()
        assertThat(Triple(a.anchor!!.pdfPage, a.anchor!!.pdfX, a.anchor!!.pdfY)).isEqualTo(Triple(7, 245f, 12f))
        assertThat(a.ink!!.strokes.map { it.x(0) to it.y(0) }).containsExactly(0f to 0f, 6f to 0f)
        assertThat(a.printed && !a.slip && a.noteOnly).isTrue()
        // Beside the right column, so it is about the right column.
        assertThat(a.anchor!!.exact).startsWith("Eleven")
        assertThat(a.anchor!!.part to a.anchor!!.label).isEqualTo(3 to "Low water")
        assertThat(TextAnchor.of(a.anchor!!.toJson())).isEqualTo(a.anchor)
    }

    @Test fun `a note beside a highlight joins it, and more words do not move the ink`() {
        draw(40f, 54f, 120f, 54f)
        draw(240f, 44f, 250f, 58f)
        val a = marks.values.single()
        assertThat(a.anchor!!.exact to a.anchor!!.pdfPage).isEqualTo("One two" to 7)
        clock += 10_000
        draw(80f, 54f, 180f, 54f)
        assertThat(marks.values.single().anchor!!.let { Triple(it.exact, it.pdfX, it.pdfY) }).isEqualTo(Triple("One two three", 115f, 12f))
    }

    @Test fun `a bar marks its own column only`() {
        draw(30f, 40f, 30f, 72f)
        assertThat(marks.values.single().anchor!!.exact).isEqualTo("One two three four five six seven eight")
    }

    @Test fun `the eraser finds ink at any scale, and the words stay`() {
        draw(40f, 54f, 120f, 54f)
        draw(240f, 44f, 250f, 58f)
        marker.erase(line(238f, 58f, 252f, 44f), scene()).forEach(::apply)
        assertThat(marks.values.single().let { it.ink to it.anchor!!.pdfPage }).isEqualTo(null to null)
        marker.undo().forEach(::apply)
        assertThat(marks.values.single().printed).isTrue()
    }

    @Test fun `a scan keeps notes by the page alone`() {
        draw(100f, 300f, 130f, 330f, emptyList())
        val a = marks.values.single()
        assertThat(a.anchor!!.let { listOf(it.exact, it.part, it.pdfPage, it.pdfX, it.pdfY) }).isEqualTo(listOf("", 3, 7, 45f, 140f))
        clock += 1000
        draw(120f, 310f, 140f, 340f, emptyList())
        assertThat(marks.values.single().ink!!.strokes).hasSize(2)
        assertThat(TextAnchor.of(a.anchor!!.toJson())).isEqualTo(a.anchor)
        marker.erase(line(90f, 320f, 150f, 320f), scene(emptyList())).forEach(::apply)
        assertThat(marks).isEmpty()
    }

    @Test fun `moved to a post-it it leaves the page`() {
        draw(500f, 44f, 510f, 60f)
        val a = marks.values.single()
        val strokes = marker.slip(a)
        assertThat(strokes.single().let { Triple(it.x(0), it.y(0), (it.box.height * 10).toInt()) }).isEqualTo(Triple(16f, 16f, 112))
        apply(marker.slip(a, strokes, a))
        assertThat(marks.values.single().let { Triple(it.slip, it.printed, it.anchor!!.pdfPage) }).isEqualTo(Triple(true, false, null))
    }

    @Test fun `two notes of one page become one`() {
        draw(240f, 44f, 250f, 58f); clock += 10_000
        draw(240f, 200f, 250f, 214f)
        val (a, b) = marks.values.toList()
        marker.join(a, b, scene()).forEach(::apply)
        assertThat(marks.values.single().ink!!.strokes.map { it.y(0) }).containsExactly(0f, 78f)
    }
}
