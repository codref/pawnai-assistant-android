package com.pawnai.assistant.skills.phone

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakePhoneBridge
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class PhoneSkillTest {
    private fun call(id: String, category: String? = null) = Invocation(
        "phone", id, listOfNotNull(category?.let { "category" to it }).toMap(), Lang.IT, "", Invocation.Source.FAST_PATH,
    )
    private fun text(r: SkillResult) = (r.speech as Speech.Text).text

    // core.cancel lines are checked in the brain's all-skills test; here only this skill's own lines.
    @Test fun fixtures() = Fixtures.assertFastPath(
        listOf(PhoneSkill()),
        Fixtures.resource("fixtures/phone.fixtures").filter { it.intent == null || it.intent!!.startsWith("phone.") },
    )

    @Test fun offWithoutCategoryPausesEverything() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(enabled = true, categories = mutableSetOf("location")))
        val r = PhoneSkill().handle(call("phone.share.off"), ctx)
        assertThat(ctx.phone.enabled).isFalse()
        assertThat(ctx.phone.categories).containsExactly("location") // the choices survive a pause
        assertThat(text(r)).startsWith("Ok, condivisione in pausa")
    }

    @Test fun offWithCategoryDropsOnlyThatOne() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(enabled = true, categories = mutableSetOf("location", "sms")))
        val r = PhoneSkill().handle(call("phone.share.off", "location"), ctx)
        assertThat(ctx.phone.enabled).isTrue()
        assertThat(ctx.phone.categories).containsExactly("sms")
        assertThat(text(r)).isEqualTo("Ok, non condivido più la posizione.")
    }

    @Test fun onWithMissingPermissionSendsToSettings() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(enabled = true, allowed = emptySet()))
        val r = PhoneSkill().handle(call("phone.share.on", "notification"), ctx)
        assertThat(ctx.phone.categories).isEmpty()
        assertThat(text(r)).contains("apri le impostazioni")
    }

    @Test fun onWhileNotRegisteredSendsToSettings() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(registered = false))
        val r = PhoneSkill().handle(call("phone.share.on"), ctx)
        assertThat(ctx.phone.enabled).isFalse()
        assertThat(text(r)).contains("apri le impostazioni")
    }

    @Test fun categoryOnWhilePausedSaysHowToResume() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(enabled = false))
        val r = PhoneSkill().handle(call("phone.share.on", "location"), ctx)
        assertThat(ctx.phone.categories).containsExactly("location")
        assertThat(text(r)).isEqualTo("Ok, la posizione è attiva, ma la condivisione è in pausa: di' \"riprendi la condivisione\".")
    }

    @Test fun resumeListsWhatIsShared() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(enabled = false, categories = mutableSetOf("notification", "location")))
        val r = PhoneSkill().handle(call("phone.share.on"), ctx)
        assertThat(ctx.phone.enabled).isTrue()
        assertThat(text(r)).isEqualTo("Ok, riprendo a condividere. Condivido con pawn-server le notifiche e la posizione.")
    }

    @Test fun statusWhenPaused() = runTest {
        val ctx = FakeSkillContext(phone = FakePhoneBridge(enabled = false, categories = mutableSetOf("sms")))
        assertThat(text(PhoneSkill().handle(call("phone.share.status"), ctx))).isEqualTo("Non condivido niente: la condivisione è in pausa.")
    }
}
