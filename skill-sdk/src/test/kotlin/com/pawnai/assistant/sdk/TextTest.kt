package com.pawnai.assistant.sdk

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class TextTest {
    @Test fun speakableStripsMarkdown() {
        val md = """
            ## Risultati
            - **demo**: 1h 02m
            - vedi [la nota](https://example.com/n) e [[Progetti|il progetto]]
            1. primo punto!
            ```
            code()
            ```
            https://example.com
        """.trimIndent()
        assertThat(Text.speakable(md))
            .isEqualTo("Risultati. demo: 1h 02m. vedi la nota e il progetto. primo punto!")
    }

    @Test fun speakableReadsTableRows() {
        assertThat(Text.speakable("| a | b |\n|:--|--:|\n| 1 | _2_ |")).isEqualTo("a, b. 1, 2.")
    }

    @Test fun speakableOfNothingIsEmpty() {
        assertThat(Text.speakable("```x```\n\n")).isEmpty()
    }
}
