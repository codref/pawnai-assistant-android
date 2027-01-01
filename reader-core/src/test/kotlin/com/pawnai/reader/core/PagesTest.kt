package com.pawnai.reader.core

import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class PagesTest {
    private fun para(block: Int, lines: Int, h: Float = 10f) = List(lines) { Row(block, it, it + 1, h, if (it == 0) 5f else 0f) }

    @Test fun `every row appears once, in order, and fits`() {
        val rnd = Random(7)
        repeat(200) {
            val rows = (0 until 30).flatMap { b ->
                if (rnd.nextInt(5) == 0) listOf(Row(b, 0, 1, 14f, 8f, keepWithNext = true)) else para(b, 1 + rnd.nextInt(9), 8f + rnd.nextInt(6))
            }
            val pages = Paginator.paginate(rows, 100f)
            assertThat(pages.flatMap { p -> p.rows.map { it.row } }).isEqualTo(rows)
            for (p in pages) assertThat(p.rows.last().let { it.top + it.row.height }).isLessThanOrEqualTo(100f)
        }
    }

    @Test fun `a heading goes with its text`() {
        val pages = Paginator.paginate(para(0, 8) + Row(1, 0, 1, 10f, 5f, keepWithNext = true) + para(2, 4), 96f)
        assertThat(pages[1].first.block).isEqualTo(1)
    }

    @Test fun `no line of a paragraph is left alone`() {
        val pages = Paginator.paginate(para(0, 8) + para(1, 5), 100f)
        assertThat(pages[1].first).isEqualTo(Row(1, 0, 1, 10f, 5f))
        val widow = Paginator.paginate(para(0, 11), 100f)
        assertThat(widow.map { it.rows.size }).containsExactly(9, 2)
    }

    @Test fun `a picture taller than the page still gets one`() {
        assertThat(Paginator.paginate(listOf(Row(0, 0, 0, 300f), Row(1, 0, 1, 10f)), 100f)).hasSize(2)
        assertThat(Paginator.paginate(emptyList(), 100f)).isEmpty()
    }
}
