package com.pawnai.assistant.sdk

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class LanguagesTest {
    @Test fun aliases() {
        assertThat(Languages.resolveAlias("Français")).isEqualTo("fr")
        assertThat(Languages.resolveAlias("inglese")).isEqualTo("en")
        assertThat(Languages.resolveAlias("de")).isEqualTo("de")
        assertThat(Languages.resolveAlias("klingon")).isNull()
    }

    @Test fun guessByFunctionWords() {
        val all = listOf("it", "en", "fr")
        assertThat(Languages.guessFromText("che ore sono adesso", all).first).isEqualTo("it")
        assertThat(Languages.guessFromText("what time is it", all).first).isEqualTo("en")
        assertThat(Languages.guessFromText("quelle heure est-il", all).first).isEqualTo("fr")
        // The framing language wins over a quoted English title.
        assertThat(Languages.guessFromText("riproduci the end of the world dalla libreria", all).first).isEqualTo("it")
        assertThat(Languages.guessFromText("xyz", all)).isEqualTo(null to 0.0)
    }
}
