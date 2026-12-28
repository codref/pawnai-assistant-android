package com.pawnai.assistant.skills.calls

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class CallsSkillTest {
    private val zone = ZoneId.of("Europe/Rome")
    /** The fake context's clock: 23 November 2026, 14:05. */
    private val now = ZonedDateTime.of(2026, 11, 23, 14, 5, 0, 0, zone)

    private class FakeDesk : CallDesk {
        override var configured = true
        var rows = listOf<CallBrief>()
        var down = false
        val shown = mutableListOf<CallBrief>()
        val prepared = mutableListOf<CallBrief>()
        override suspend fun upcoming(today: LocalDate) = if (down) throw IOException("unreachable") else rows
        override fun show(brief: CallBrief) { shown += brief }
        override fun prepare(brief: CallBrief) { prepared += brief }
    }

    private val desk = FakeDesk()
    private val skill = CallsSkill()
    private fun call(title: String, start: ZonedDateTime, vararg who: String, prep: String = "") =
        CallBrief(title, title, start, start.plusMinutes(30), who.toList(), prep = prep)

    private suspend fun say(intent: String, lang: Lang = Lang.IT): String {
        val ctx = FakeSkillContext(lang = lang, services = Services.of(CallDesk::class to desk))
        return (skill.handle(Invocation(skillId = "calls", intentId = intent, slots = emptyMap(), utterance = "", lang = lang, source = Invocation.Source.FAST_PATH), ctx).speech as Speech.Text).text
    }

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(skill), Fixtures.resource("fixtures/calls.fixtures"))

    @Test fun readsTheSharedContract() {
        val o = PawnHttp.parse(javaClass.getResource("/contracts/voice/alerts.json")!!.readText())
        val b = CallBrief.of(((o["calls"] as JsonArray)[0] as JsonObject)["brief"] as JsonObject, zone)!!
        assertThat(b.session).isEqualTo("Product weekly 2026-12-27")
        assertThat(b.sentence(b.start.minusMinutes(10), Lang.IT)).isEqualTo("Tra 10 minuti: Product weekly, con Ada e Bob.")
        assertThat(b.sentence(b.start.minusSeconds(40), Lang.EN)).isEqualTo("In a minute: Product weekly, with Ada and Bob.")
        assertThat(b.sentence(b.start.plusMinutes(3), Lang.IT)).isEqualTo("È già iniziata: Product weekly, con Ada e Bob.")
        assertThat(b.commitments).containsExactly("Mine: send the draft")
        assertThat(b.joinUrl).isEqualTo("https://meet.example/x")
    }

    @Test fun namesAndTitlesAreCleaned() {
        assertThat(call("Q1 / budget: “finale” è qui", now).session).isEqualTo("Q1 budget finale è qui 2026-11-23")
        assertThat(call("///", now).session).isEqualTo("Call 2026-11-23")
        assertThat(call("x", now, "Ada L <a@b>", "bob@b.it", "Carla (HR)", "Dan", "Eve").people(Lang.IT)).isEqualTo("Ada, bob, Carla e altri 2")
        assertThat(CallBrief.of(PawnHttp.parse("""{"title":"x","start":"2026-11-23T15:00","join_url":"javascript:alert(1)"}"""), zone)!!.joinUrl).isEmpty()
    }

    @Test fun onlyRealCallsCount() {
        fun ev(extra: String) = CallBrief.ofEvent(PawnHttp.parse("""{"id":"e","title":"x","start":"2026-11-23T15:00:00+01:00"$extra}"""), zone)
        assertThat(ev("")?.startKey).isEqualTo("2026-11-23T15:00:00+01:00")
        assertThat(ev(""","cancelled":true""")).isNull()
        assertThat(ev(""","my_response":"declined"""")).isNull()
        assertThat(ev(""","end":"2026-11-24T15:00:00+01:00"""")).isNull()
        assertThat(CallBrief.ofEvent(PawnHttp.parse("""{"id":"e","title":"x","start":"2026-11-23"}"""), zone)).isNull()
    }

    @Test fun listsWhatIsLeftToday() = runTest {
        desk.rows = listOf(call("Finita", now.minusHours(2)), call("Standup", now.plusMinutes(25)), call("Domani", now.plusDays(1)))
        assertThat(say("calls.today")).isEqualTo("Oggi hai una riunione: alle 14:30 Standup.")
        desk.rows = desk.rows + call("Budget", now.plusHours(3))
        assertThat(say("calls.today", Lang.EN)).isEqualTo("You have 2 meetings today: Standup at 14:30, Budget at 17:05.")
        desk.rows = emptyList()
        assertThat(say("calls.today")).isEqualTo("Oggi non hai altre riunioni.")
    }

    @Test fun preparesTheNextOne() = runTest {
        desk.rows = listOf(call("In corso", now.minusMinutes(5)), call("Budget", now.plusMinutes(55), "Ada", prep = "- chiedere del Q1"))
        assertThat(say("calls.prep")).isEqualTo("Budget, alle 15:00, con Ada. La preparazione è sullo schermo.")
        assertThat(desk.shown.single().title).isEqualTo("Budget")
        assertThat(desk.prepared).isEmpty()
        desk.rows = listOf(call("Lancio", now.plusDays(1)))
        assertThat(say("calls.prep")).isEqualTo("Lancio, domani alle 14:05. Preparo gli appunti e li metto sullo schermo.")
        assertThat(desk.prepared).hasSize(1)
        desk.rows = emptyList()
        assertThat(say("calls.prep")).isEqualTo("Non vedo riunioni fino a domani.")
    }

    @Test fun saysWhyItCannot() = runTest {
        desk.down = true
        assertThat(say("calls.today")).isEqualTo("Non riesco a leggere il calendario.")
        desk.configured = false
        assertThat(say("calls.today")).isEqualTo("Per il calendario mi serve pawn-server.")
    }
}
