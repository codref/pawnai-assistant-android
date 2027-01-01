package com.pawnai.reader.core

/** One measured line (or picture) of an article. Heights in pixels; [start], [end] are display chars of the block. */
data class Row(
    val block: Int,
    val start: Int,
    val end: Int,
    val height: Float,
    /** Space above, dropped at the top of a page. */
    val gap: Float = 0f,
    /** A heading does not end a page. */
    val keepWithNext: Boolean = false,
)

data class PlacedRow(val row: Row, val top: Float)

data class Page(val rows: List<PlacedRow>) {
    val first: Row get() = rows.first().row
}

/** Rows → pages: nothing is cut, headings stay with their text, no single line is left alone. */
object Paginator {
    fun paginate(rows: List<Row>, height: Float): List<Page> {
        val pages = mutableListOf<Page>()
        var i = 0
        while (i < rows.size) {
            var end = i
            var y = 0f
            while (end < rows.size) {
                val need = (if (end == i) 0f else rows[end].gap) + rows[end].height
                if (end > i && y + need > height) break
                y += need
                end++
            }
            if (end < rows.size) end = goodBreak(rows, i, end)
            var top = 0f
            pages += Page(rows.subList(i, end).mapIndexed { n, r ->
                if (n > 0) top += r.gap
                PlacedRow(r, top).also { top += r.height }
            })
            i = end
        }
        return pages
    }

    /** Moves the break up when it would strand a heading or one line of a paragraph. */
    private fun goodBreak(rows: List<Row>, from: Int, at: Int): Int {
        var end = at
        val last = rows[end - 1]
        val lines = { b: Int -> rows.count { it.block == b } }
        // Orphan: the paragraph's first line alone at the bottom. Widow: its last line alone on top of the next page.
        val orphan = last.block == rows[end].block && (end - 2 < from || rows[end - 2].block != last.block) && lines(last.block) > 1
        val widow = last.block == rows[end].block && (end + 1 >= rows.size || rows[end + 1].block != last.block) && lines(last.block) > 2
        if (orphan || widow) end--
        while (end - 1 > from && rows[end - 1].keepWithNext) end--
        // Never an empty page, nor one that lost most of its lines to these rules.
        return if (end - from < (at - from + 1) / 2) at else end
    }

    /** The page that shows article position [offset]. */
    fun pageOf(pages: List<Page>, article: Article, offset: Int): Int = pages.indexOfLast { p ->
        val r = p.rows.firstOrNull { article.blocks[it.row.block].root.isNotEmpty() }?.row ?: return@indexOfLast false
        article.blocks[r.block].root[r.start] <= offset
    }.coerceAtLeast(0)
}
