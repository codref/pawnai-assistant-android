package com.pawnai.assistant.ui.pawn

/**
 * A reply cut into the pieces a reader can pick: paragraphs, list items, headings, code fences and tables.
 * [source] is the block's markdown as written, what a quote carries back into the prompt.
 */
sealed interface Block {
    val source: String

    data class Heading(val level: Int, val text: String, override val source: String) : Block
    data class Para(val text: String, override val source: String) : Block
    /** One list item; [marker] is `•` for bullets, `3.` for numbered ones. */
    data class Item(val marker: String, val text: String, override val source: String) : Block
    data class Code(val lang: String, val text: String, override val source: String) : Block
    /** Table rows, separator line dropped; the first row is the header when the markdown had one. */
    data class Table(val rows: List<List<String>>, override val source: String) : Block
}

private val FENCE_OPEN = Regex("^\\s*```\\s*([\\w+-]*)\\s*$")
private val FENCE_CLOSE = Regex("^\\s*```\\s*$")
private val ITEM = Regex("^\\s*([-*+•]|\\d+[.)])\\s+(.*)$")
private val HEADING = Regex("^\\s*(#{1,6})\\s+(.*)$")
private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{3,}")

/** Splits markdown into [Block]s. Blank lines end paragraphs; consecutive `|` lines make one table. */
fun splitBlocks(md: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = md.replace("\r\n", "\n").lines()
    val para = mutableListOf<String>()
    val table = mutableListOf<String>()

    fun flushPara() {
        if (para.isEmpty()) return
        val src = para.joinToString("\n")
        out += Block.Para(para.joinToString(" ") { it.trim() }, src)
        para.clear()
    }
    fun flushTable() {
        if (table.isEmpty()) return
        val rows = table.filterNot { TABLE_SEP.containsMatchIn(it) }
            .map { r -> r.trim().trim('|').split('|').map { it.trim() } }
        out += Block.Table(rows, table.joinToString("\n"))
        table.clear()
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val open = FENCE_OPEN.matchEntire(line)
        if (open != null) {
            flushPara(); flushTable()
            val body = mutableListOf<String>()
            var j = i + 1
            while (j < lines.size && !FENCE_CLOSE.matches(lines[j])) { body += lines[j]; j++ }
            val end = minOf(j, lines.size - 1)
            out += Block.Code(open.groupValues[1], body.joinToString("\n"), lines.subList(i, end + 1).joinToString("\n"))
            i = j + 1
            continue
        }
        when {
            line.isBlank() -> { flushPara(); flushTable() }
            line.trimStart().startsWith("|") -> { flushPara(); table += line }
            else -> {
                flushTable()
                val h = HEADING.matchEntire(line)
                val item = ITEM.matchEntire(line)
                when {
                    h != null -> { flushPara(); out += Block.Heading(h.groupValues[1].length, h.groupValues[2].trim(), line) }
                    item != null -> {
                        flushPara()
                        val m = item.groupValues[1]
                        out += Block.Item(if (m[0].isDigit()) m else "•", item.groupValues[2].trim(), line)
                    }
                    else -> para += line
                }
            }
        }
        i++
    }
    flushPara(); flushTable()
    return out
}

/** The picked blocks as a markdown quote, one `>` line per source line, blocks separated by a bare `>`. */
fun quote(blocks: List<Block>): String =
    blocks.joinToString("\n>\n") { b -> b.source.lines().joinToString("\n") { "> $it".trimEnd() } }

/** The picked blocks as plain text (for the clipboard and for speaking). */
fun plain(blocks: List<Block>): String = blocks.joinToString("\n") { b ->
    when (b) {
        is Block.Heading -> b.text
        is Block.Para -> b.text
        is Block.Item -> "${b.marker} ${b.text}"
        is Block.Code -> b.text
        is Block.Table -> b.rows.joinToString("\n") { it.joinToString("  ·  ") }
    }
}
