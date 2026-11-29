package com.pawnai.assistant.skills.timer

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.FakeTimerService
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class TimerSkillTest {
    private val skill = TimerSkill()

    private fun call(intent: String, slots: Map<String, Any> = emptyMap(), lang: Lang = Lang.IT) =
        Invocation("timer", intent, slots, lang, "", Invocation.Source.FAST_PATH)

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(TimerSkill()), Fixtures.resource("fixtures/timer.fixtures"))

    @Test fun startsTimerAndShowsCountdown() = runTest {
        val ctx = FakeSkillContext()
        val r = skill.handle(call("timer.set", mapOf("duration" to 300)), ctx)
        assertThat(ctx.timers.started).containsExactly(300 to "Timer di 5 minuti")
        assertThat((r.speech as Speech.Text).text).isEqualTo("Timer di 5 minuti avviato.")
        assertThat((r.card as Card.Countdown).totalSeconds).isEqualTo(300)
        assertThat(ctx.timers.list()).hasSize(1)
    }

    @Test fun startsNamedTimer() = runTest {
        val ctx = FakeSkillContext(lang = Lang.EN)
        val r = skill.handle(call("timer.set", mapOf("duration" to 600, "name" to "pasta"), Lang.EN), ctx)
        assertThat((r.speech as Speech.Text).text).isEqualTo("pasta timer set for 10 minutes.")
        assertThat(ctx.timers.list().single().name).isEqualTo("pasta")
    }

    @Test fun reportsFailure() = runTest {
        val ctx = FakeSkillContext(lang = Lang.EN, timers = FakeTimerService(accept = false))
        val r = skill.handle(call("timer.set", mapOf("duration" to 60), Lang.EN), ctx)
        assertThat((r.speech as Speech.Text).text).isEqualTo("I couldn't set the timer.")
        assertThat(r.card).isNull()
    }

    @Test fun statusOfSingleTimer() = runTest {
        val ctx = FakeSkillContext()
        skill.handle(call("timer.set", mapOf("duration" to 300)), ctx)
        val r = skill.handle(call("timer.status"), ctx)
        assertThat((r.speech as Speech.Text).text).contains("mancano")
        assertThat((r.speech as Speech.Text).text).contains("5 minuti")
    }

    @Test fun cancelsSoleTimer() = runTest {
        val ctx = FakeSkillContext()
        skill.handle(call("timer.set", mapOf("duration" to 120)), ctx)
        val r = skill.handle(call("timer.cancel"), ctx)
        assertThat((r.speech as Speech.Text).text).contains("cancellato")
        assertThat(ctx.timers.list()).isEmpty()
    }

    @Test fun pauseAndResume() = runTest {
        val ctx = FakeSkillContext()
        skill.handle(call("timer.set", mapOf("duration" to 300, "name" to "pasta")), ctx)
        val paused = skill.handle(call("timer.pause", mapOf("name" to "pasta")), ctx)
        assertThat((paused.speech as Speech.Text).text).contains("pausa")
        assertThat(ctx.timers.list().single().paused).isTrue()
        val resumed = skill.handle(call("timer.resume", mapOf("name" to "pasta")), ctx)
        assertThat((resumed.speech as Speech.Text).text).contains("ripreso")
        assertThat(ctx.timers.list().single().paused).isFalse()
    }

    @Test fun addsTime() = runTest {
        val ctx = FakeSkillContext()
        skill.handle(call("timer.set", mapOf("duration" to 60)), ctx)
        val r = skill.handle(call("timer.add", mapOf("duration" to 120)), ctx)
        assertThat(ctx.timers.list().single().remainingSeconds).isEqualTo(180)
        assertThat((r.speech as Speech.Text).text).contains("Aggiunti")
    }

    @Test fun subtractClampsToOneSecond() = runTest {
        val ctx = FakeSkillContext()
        val t = ctx.timers.start(30, null, "short")!!
        val trimmed = ctx.timers.subtract(60, t.id)
        assertThat(trimmed).isNotNull
        assertThat(trimmed!!.remainingSeconds).isEqualTo(1)
    }

    @Test fun subtractRejectsRinging() = runTest {
        val ctx = FakeSkillContext()
        val t = ctx.timers.start(120, null, "t")!!
        ctx.timers.fire(t.id)
        assertThat(ctx.timers.subtract(60, t.id)).isNull()
    }

    @Test fun asksWhichWhenAmbiguous() = runTest {
        val ctx = FakeSkillContext()
        skill.handle(call("timer.set", mapOf("duration" to 60, "name" to "pasta")), ctx)
        skill.handle(call("timer.set", mapOf("duration" to 120, "name" to "forno")), ctx)
        val r = skill.handle(call("timer.cancel"), ctx)
        assertThat((r.speech as Speech.Text).text).contains("Quale timer")
        assertThat(ctx.timers.list()).hasSize(2)
    }

    @Test fun dismissRingingViaCancel() = runTest {
        val ctx = FakeSkillContext()
        val t = ctx.timers.start(60, "pasta", "pasta")!!
        ctx.timers.fire(t.id)
        val r = skill.cancel(ctx)
        assertThat(r).isNotNull
        assertThat((r!!.speech as Speech.Text).text).contains("spento")
        assertThat(ctx.timers.list()).isEmpty()
    }

    @Test fun dismissIntent() = runTest {
        val ctx = FakeSkillContext(lang = Lang.EN)
        val t = ctx.timers.start(30, null, "timer")!!
        ctx.timers.fire(t.id)
        val r = skill.handle(call("timer.dismiss", lang = Lang.EN), ctx)
        assertThat((r.speech as Speech.Text).text).contains("silenced")
    }
}
