package com.pawnai.assistant.ui

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class LinksTest {
    @Test
    fun `web links open as they are`() {
        assertThat(linkTarget("https://e.example/a?b=1", "https://pawn.lan")).isEqualTo("https://e.example/a?b=1")
        assertThat(linkTarget("https://e.example/b.onion", "")).isEqualTo("https://e.example/b.onion")
    }

    @Test
    fun `onion links open in the portal's Tor browser`() {
        assertThat(linkTarget("http://abc.onion/a?x=1&y=2", "https://pawn.lan/"))
            .isEqualTo("https://pawn.lan/portal/#/browser?profile=tor&url=http%3A%2F%2Fabc.onion%2Fa%3Fx%3D1%26y%3D2")
        assertThat(linkTarget("http://abc.onion/", "")).isNull()
    }

    @Test
    fun `anything else is not a link`() {
        for (bad in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/a", "tel:112", "not a url", ""))
            assertThat(linkTarget(bad, "https://pawn.lan")).describedAs(bad).isNull()
    }
}
