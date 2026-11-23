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
    private fun call(seconds: Int, lang: Lang = Lang.IT) =
        Invocation("timer", "timer.set", mapOf("duration" to seconds), lang, "", Invocation.Source.FAST_PATH)

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(TimerSkill()), Fixtures.resource("fixtures/timer.fixtures"))

    @Test fun startsSystemTimerAndShowsCountdown() = runTest {
        val ctx = FakeSkillContext()
        val r = TimerSkill().handle(call(300), ctx)
        assertThat(ctx.timers.started).containsExactly(300 to "Timer di 5 minuti")
        assertThat((r.speech as Speech.Text).text).isEqualTo("Timer di 5 minuti avviato.")
        assertThat((r.card as Card.Countdown).totalSeconds).isEqualTo(300)
    }

    @Test fun reportsFailure() = runTest {
        val ctx = FakeSkillContext(lang = Lang.EN, timers = FakeTimerService(accept = false))
        val r = TimerSkill().handle(call(60, Lang.EN), ctx)
        assertThat((r.speech as Speech.Text).text).isEqualTo("I couldn't set the timer.")
        assertThat(r.card).isNull()
    }
}
