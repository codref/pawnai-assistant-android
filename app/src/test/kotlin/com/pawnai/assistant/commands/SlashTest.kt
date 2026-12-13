package com.pawnai.assistant.commands

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class SlashTest {
    @Test fun parsesNameAndArgs() {
        assertThat(Slash.parse("/ask  what's up ")).isEqualTo(SlashInput("ask", "what's up"))
        assertThat(Slash.parse("  /NEW")).isEqualTo(SlashInput("new", ""))
        assertThat(Slash.parse("/")).isEqualTo(SlashInput("", ""))
    }

    @Test fun plainTextAndDoubleSlashAreNotCommands() {
        assertThat(Slash.parse("che ore sono")).isNull()
        assertThat(Slash.parse("//etc/hosts")).isNull()
    }

    @Test fun resolvesAliases() {
        assertThat(Slash.resolve("reset")?.name).isEqualTo("new")
        assertThat(Slash.resolve("claim")?.intent).isEqualTo("pawn.resume")
        assertThat(Slash.resolve("nope")).isNull()
    }

    @Test fun filterRanksPrefixBeforeFuzzyAndUnavailableLast() {
        assertThat(Slash.filter("").size).isEqualTo(Slash.ALL.size)
        assertThat(Slash.filter("re").map { it.name }).startsWith("resume", "read", "repeat")
        assertThat(Slash.filter("nw").map { it.name }).contains("new")
        assertThat(Slash.filter("s").last().available).isFalse()
    }

    @Test fun namesAndAliasesAreUnique() {
        val all = Slash.ALL.flatMap { listOf(it.name) + it.aliases }
        assertThat(all).doesNotHaveDuplicates()
    }
}
