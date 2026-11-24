package com.pawnai.assistant.skills.handsfree

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeHandsFree
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class HandsFreeSkillTest {
    private fun call(id: String) = Invocation("handsfree", id, emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH)

    // core.cancel lines are checked in the brain's all-skills test; here only this skill's own lines.
    @Test fun fixtures() = Fixtures.assertFastPath(
        listOf(HandsFreeSkill()),
        Fixtures.resource("fixtures/handsfree.fixtures").filter { it.intent == null || it.intent!!.startsWith("handsfree.") },
    )

    @Test fun offStopsListeningAndEndsSession() = runTest {
        val ctx = FakeSkillContext(handsFree = FakeHandsFree(on = true))
        val r = HandsFreeSkill().handle(call("handsfree.off"), ctx)
        assertThat(ctx.handsFree.on).isFalse()
        assertThat(r.endSession).isTrue()
        assertThat((r.speech as Speech.Text).text).startsWith("Ok, smetto di ascoltare")
    }

    @Test fun onCanBeRefusedOutsideTheApp() = runTest {
        val ctx = FakeSkillContext(handsFree = FakeHandsFree(on = false, allowOn = false))
        val r = HandsFreeSkill().handle(call("handsfree.on"), ctx)
        assertThat(ctx.handsFree.on).isFalse()
        assertThat((r.speech as Speech.Text).text).contains("apri l'app")
    }
}
