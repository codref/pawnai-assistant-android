package com.pawnai.assistant.skills.language

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class LanguageSkillTest {
    private class FakeControl(var allowed: List<Lang>) : LanguageControl {
        var mode = LanguageControl.AUTO
        override fun allowed() = allowed
        override fun mode() = mode
        override fun setMode(mode: String): Boolean {
            if (mode != LanguageControl.AUTO && Lang.of(mode) !in allowed) return false
            this.mode = mode; return true
        }
    }

    private val control = FakeControl(listOf(Lang.IT, Lang.EN, Lang.FR))
    private fun ctx(lang: Lang = Lang.IT) = FakeSkillContext(lang = lang, services = Services.of(LanguageControl::class to control))
    private fun call(language: String?) = Invocation(
        "language", "language.set", listOfNotNull(language?.let { "language" to it }).toMap(), Lang.IT, "", Invocation.Source.FAST_PATH,
    )
    private suspend fun said(language: String?, lang: Lang = Lang.IT) =
        (LanguageSkill().handle(call(language), ctx(lang)).speech as Speech.Text).text

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(LanguageSkill()), Fixtures.resource("fixtures/language.fixtures"))

    @Test fun locksAndConfirmsInTheNewLanguage() = runTest {
        assertThat(said("fr")).isEqualTo("D'accord, je parle français.")
        assertThat(control.mode).isEqualTo("fr")
    }

    @Test fun autoNeedsTwoLanguages() = runTest {
        assertThat(said(null)).startsWith("Lingua automatica")
        assertThat(control.mode).isEqualTo(LanguageControl.AUTO)
        control.allowed = listOf(Lang.IT)
        assertThat(said("auto")).startsWith("Conosco una sola lingua")
    }

    @Test fun languageNotEnabled() = runTest {
        assertThat(said("de", Lang.EN)).isEqualTo("I don't speak that language. Enabled languages: Italian, English, French.")
        assertThat(control.mode).isEqualTo(LanguageControl.AUTO)
    }
}
