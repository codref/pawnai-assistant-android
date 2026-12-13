package com.pawnai.assistant.ui.pawn

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class ReplyBlocksTest {
    private val md = """
        # Plan
        First line of a paragraph
        that wraps.

        - one
        * two
        3. three

        ```kotlin
        val x = 1

        val y = 2
        ```
        | a | b |
        |---|---|
        | 1 | 2 |
        Tail.
    """.trimIndent()

    @Test fun splitsEveryKindOfBlock() {
        val b = splitBlocks(md)
        assertThat(b.map { it::class.simpleName }).containsExactly("Heading", "Para", "Item", "Item", "Item", "Code", "Table", "Para")
        assertThat((b[0] as Block.Heading).text).isEqualTo("Plan")
        assertThat((b[1] as Block.Para).text).isEqualTo("First line of a paragraph that wraps.")
        assertThat((b[2] as Block.Item).marker).isEqualTo("•")
        assertThat((b[4] as Block.Item).marker).isEqualTo("3.")
        assertThat((b[5] as Block.Code).let { it.lang to it.text }).isEqualTo("kotlin" to "val x = 1\n\nval y = 2")
        assertThat((b[6] as Block.Table).rows).containsExactly(listOf("a", "b"), listOf("1", "2"))
    }

    @Test fun unclosedFenceTakesTheRest() {
        val b = splitBlocks("intro\n```\ncode\nmore")
        assertThat(b).hasSize(2)
        assertThat((b[1] as Block.Code).text).isEqualTo("code\nmore")
    }

    @Test fun plainTextIsOneParagraphAndEmptyIsNothing() {
        assertThat(splitBlocks("Ciao, sono Pawn.")).containsExactly(Block.Para("Ciao, sono Pawn.", "Ciao, sono Pawn."))
        assertThat(splitBlocks("  \n\n")).isEmpty()
    }

    @Test fun quoteKeepsTheMarkdownAndPlainDropsIt() {
        val b = splitBlocks("- **one**\n\nsecond")
        assertThat(quote(b)).isEqualTo("> - **one**\n>\n> second")
        assertThat(plain(b)).isEqualTo("• **one**\nsecond")
    }
}
