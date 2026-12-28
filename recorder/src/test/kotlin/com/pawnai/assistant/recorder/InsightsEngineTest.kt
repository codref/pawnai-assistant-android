package com.pawnai.assistant.recorder

import com.pawnai.assistant.recorder.InsightsView.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsEngineTest {
    private val rate = 100
    private val asks = mutableListOf<InsightsAsk>()
    private val heard = mutableListOf<Int>()
    private var probe: InsightsException? = InsightsException("empty", 422)
    private var failure: InsightsException? = null
    private var deaf: String? = null
    private var stuck = false
    private val words = List(30) { "parola$it" }.joinToString(" ")
    private fun card(text: String) = InsightCard("", "question", text)
    private var answer = InsightsAnswer("riassunto", listOf("budget"), listOf(card("uno"), card("due")))

    private fun TestScope.engine(scope: CoroutineScope = backgroundScope) = InsightsEngine(
        scope,
        transcribe = { pcm, r -> heard += pcm.size / r; if (stuck) awaitCancellation(); deaf?.let { error(it) }; words },
        ask = { a -> if (a.text.isEmpty()) probe?.let { throw it }; asks += a; failure?.let { throw it }; answer },
        clock = { currentTime },
    )

    /** [seconds] of speech, one block a second, on the test's clock. */
    private fun TestScope.speak(e: InsightsEngine, seconds: Int, level: Int = 1_000) = repeat(seconds) {
        e.feed(ShortArray(rate) { level.toShort() }, rate)
        advanceTimeBy(1_000)
    }

    @Test fun cutsAtAQuietMomentOrAtThirtySeconds() = runTest {
        val e = engine(); e.start(); advanceTimeBy(10)
        speak(e, 22); speak(e, 1, level = 0)
        speak(e, 31)
        assertThat(heard).containsExactly(23, 30)
    }

    @Test fun asksOnceAMinuteAndShowsOneCardAtATime() = runTest {
        val e = engine(); e.start("ev1"); advanceTimeBy(10)
        assertThat(e.view.value.state).isEqualTo(State.LISTENING)
        speak(e, 59)
        assertThat(asks).isEmpty()
        speak(e, 6)
        assertThat(asks).hasSize(1)
        assertThat(asks[0].eventId).isEqualTo("ev1")
        assertThat(e.view.value.cards.map { it.text }).containsExactly("uno")
        assertThat(e.view.value.topics).containsExactly("budget")
        answer = InsightsAnswer("due", listOf("rilascio"))
        speak(e, 62)
        assertThat(e.view.value.cards.map { it.text }).containsExactly("uno", "due")
        assertThat(asks[1].summary).isEqualTo("riassunto")
        assertThat(asks[1].shown).containsExactly("uno", "due")
        assertThat(asks[1].text.split(" ").size).isEqualTo(60) // only what was said since
        assertThat(e.view.value.topics).containsExactly("rilascio")
        e.finish(); advanceTimeBy(5_000)
        assertThat(e.view.value.state).isEqualTo(State.RECAP)
        assertThat(e.view.value.topics).containsExactly("budget", "rilascio")
    }

    @Test fun theEndUsesWhatIsLeftAndShowsEverything() = runTest {
        val e = engine(); e.start(); advanceTimeBy(10)
        speak(e, 8)
        e.finish()
        assertThat(e.view.value.state).isEqualTo(State.FINISHING)
        speak(e, 5) // nothing more is taken
        assertThat(heard).containsExactly(8)
        assertThat(e.view.value.state).isEqualTo(State.RECAP)
        assertThat(e.view.value.cards).hasSize(2)
    }

    @Test fun textSurvivesAServerThatIsDown() = runTest {
        val e = engine(); e.start(); advanceTimeBy(10)
        failure = InsightsException("unreachable")
        speak(e, 65)
        assertThat(e.view.value.state).isEqualTo(State.OFFLINE)
        failure = null
        speak(e, 65)
        assertThat(asks.last().text).startsWith(asks.first().text)
        assertThat(e.view.value.state).isEqualTo(State.LISTENING)
        assertThat(e.view.value.error).isEmpty()
    }

    @Test fun anOldServerTurnsItOffAndAnAbsentOneIsTriedAgain() = runTest {
        probe = InsightsException("HTTP 404", 404)
        val e = engine(); e.start(); advanceTimeBy(10)
        assertThat(e.view.value.state).isEqualTo(State.UNSUPPORTED)
        speak(e, 70)
        assertThat(heard).isEmpty()
        probe = InsightsException("unreachable")
        e.start(); advanceTimeBy(10)
        assertThat(e.view.value.state).isEqualTo(State.OFFLINE)
        probe = InsightsException("empty", 422)
        advanceTimeBy(31_000)
        assertThat(e.view.value.state).isEqualTo(State.LISTENING)
    }

    @Test fun aSlowServerLosesTheOldestAudioOnly() = runTest {
        stuck = true
        val e = engine(); e.start(); advanceTimeBy(10)
        speak(e, 30 * 12)
        assertThat(heard).hasSize(1) // one at a time; feeding never waited for it
    }

    @Test fun aFailedTranscriptionIsSaid() = runTest {
        deaf = "waiting for Wi-Fi"
        val e = engine(); e.start(); advanceTimeBy(10)
        speak(e, 31)
        assertThat(e.view.value.state).isEqualTo(State.OFFLINE)
        assertThat(e.view.value.error).isEqualTo("waiting for Wi-Fi")
    }

    @Test fun pausedHearsNothing() = runTest {
        val e = engine(); e.start(paused = true); advanceTimeBy(10)
        speak(e, 40)
        assertThat(heard).isEmpty()
        assertThat(e.view.value.state).isEqualTo(State.PAUSED)
        e.pause(false)
        assertThat(e.view.value.state).isEqualTo(State.LISTENING)
    }

    @Test fun cardsArePinnedOnceAndDismissed() = runTest {
        val e = engine(); e.start(); advanceTimeBy(10)
        speak(e, 8); e.finish(); advanceTimeBy(3_000)
        val (one, two) = e.view.value.cards
        assertThat(e.pin(one.id)?.text).isEqualTo("uno")
        assertThat(e.pin(one.id)).isNull()
        e.dismiss(two.id)
        assertThat(e.view.value.cards.single().pinned).isTrue()
        e.drop()
        assertThat(e.view.value).isEqualTo(InsightsView())
    }
}
