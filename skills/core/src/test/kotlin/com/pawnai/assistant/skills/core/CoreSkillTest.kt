package com.pawnai.assistant.skills.core

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class CoreSkillTest {
    @Test fun fixtures() = Fixtures.assertFastPath(listOf(CoreSkill()), Fixtures.resource("fixtures/core.fixtures"))

    @Test fun helpListsSkillSummaries() = runTest {
        val ctx = FakeSkillContext(
            manifests = listOf(
                SkillManifest("clock", mapOf(Lang.IT to "Orologio"), mapOf(Lang.IT to "dirti l'ora")),
                SkillManifest("timer", mapOf(Lang.IT to "Timer"), mapOf(Lang.IT to "impostare un timer")),
            ),
        )
        val r = CoreSkill().handle(Invocation("core", "core.help", emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH), ctx)
        assertThat((r.speech as Speech.Text).text).isEqualTo("Posso dirti l'ora e impostare un timer.")
    }
}
