package com.pawnai.assistant.phonebridge

import com.pawnai.assistant.phonebridge.Alert.Kind.CALL
import com.pawnai.assistant.phonebridge.Alert.Kind.REMINDER
import com.pawnai.assistant.phonebridge.Alert.State.QUIET
import com.pawnai.assistant.phonebridge.Alert.State.RUNG
import com.pawnai.assistant.phonebridge.Alert.State.WAITING
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.str
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class AlertBookTest {
    private val now = Instant.parse("2026-12-27T08:00:00Z").toEpochMilli()
    private val min = 60_000L
    private fun reminder(id: String, at: Long, state: Alert.State = WAITING) = Alert(REMINDER, id, at, "text $id", state)
    private fun call(id: String, at: Long, start: Long = at + 10 * min) =
        Alert(CALL, id, at, "call $id", startKey = "$start", start = start, over = start + 30 * min, brief = PawnHttp.parse("""{"title":"call $id"}"""))
    private fun feed(vararg a: Alert, errors: Set<String> = emptySet()) = AlertFeed(a.filter { it.kind == REMINDER }, a.filter { it.kind == CALL }, errors)

    @Test fun readsTheSharedContract() {
        val text = javaClass.getResource("/contracts/voice/alerts.json")!!.readText()
        val feed = AlertFeed.of(PawnHttp.parse(text))
        assertThat(feed.reminders.map { it.text to it.state }).containsExactly("chiamare Anna" to WAITING, "rinnovare il dominio" to QUIET)
        assertThat(feed.reminders[1].guess).isTrue()
        val c = feed.calls.single()
        assertThat(c.at).isEqualTo(Instant.parse("2026-12-27T13:00:00Z").toEpochMilli())
        assertThat(c.start - c.at).isEqualTo(10 * min)
        assertThat(c.over).isEqualTo(Instant.parse("2026-12-27T14:00:00Z").toEpochMilli())
        assertThat(c.brief?.str("join_url")).isEqualTo("https://meet.example/x")
        val book = AlertBook().merge(feed, now)
        assertThat(book.next()).isEqualTo(Instant.parse("2026-12-27T09:30:00Z").toEpochMilli())
        assertThat(AlertBook.decode(book.encode())).isEqualTo(book)
    }

    @Test fun whatRangHereDoesNotRingAgain() {
        val r = reminder("a", now)
        val book = AlertBook().merge(feed(r), now)
        assertThat(book.due(now)).containsExactly(r)
        val rang = book.wentOff(r.key, ring = true)
        assertThat(rang.next()).isNull()
        assertThat(rang.merge(feed(r.copy(state = QUIET)), now + min)[r.key]?.state).isEqualTo(RUNG)
        // The claim never got through: the server still has it open.
        assertThat(rang.merge(feed(r), now + min).due(now + min)).isEmpty()
        // Moved elsewhere: a new time rings again.
        assertThat(rang.merge(feed(r.copy(at = now + 60 * min)), now + min).next()).isEqualTo(now + 60 * min)
    }

    @Test fun aLateAlarmStillRingsWhenTheServerWentFirst() {
        val r = reminder("a", now)
        val book = AlertBook().merge(feed(r), now - min)
        assertThat(book.merge(feed(r.copy(state = QUIET)), now + 3 * min).due(now + 3 * min)).hasSize(1)
        assertThat(book.merge(feed(r.copy(state = QUIET)), now + 60 * min).due(now + 60 * min)).isEmpty()
        // First seen a day late: listed only.
        assertThat(AlertBook().merge(feed(reminder("old", now - 24 * 60 * min)), now)["REMINDER:old"]?.state).isEqualTo(QUIET)
    }

    @Test fun doneAndSnoozedOfflineHoldUntilTheServerKnows() {
        val a = reminder("a", now); val b = reminder("b", now)
        val book = AlertBook().merge(feed(a, b), now).wentOff(a.key, true).wentOff(b.key, true).done("a").snooze(b.key, now + 10 * min)
        assertThat(book.ops).containsExactly(AlertOp("a"), AlertOp("b", now + 10 * min))
        val stale = book.merge(feed(a, b), now)
        assertThat(stale.reminders.map { it.id to it.at }).containsExactly("b" to now + 10 * min)
        val told = stale.sent(book.ops[0]).sent(book.ops[1]).merge(feed(b.copy(at = now + 10 * min)), now)
        assertThat(told.ops).isEmpty()
        assertThat(told.next()).isEqualTo(now + 10 * min)
        assertThat(AlertBook.decode(book.encode())).isEqualTo(book)
    }

    @Test fun aCallCardStaysUntilTheCallIsOver() {
        val c = call("e", now)
        val rang = AlertBook().merge(feed(c), now - min).wentOff(c.key, true)
        assertThat(rang[c.key]?.open).isTrue()
        assertThat(rang.merge(feed(c), now).due(now)).isEmpty()
        assertThat(rang.merge(feed(), now + 12 * min).calls).hasSize(1) // started: the feed drops it, the card stays
        assertThat(rang.merge(feed(), now + 5 * min).calls).isEmpty() // not started and gone: cancelled or moved
        assertThat(rang.merge(feed(), now + 41 * min).calls).isEmpty()
        val closed = rang.close(c.key).merge(feed(c), now + min)
        assertThat(closed.calls.single().open).isFalse()
        assertThat(closed.next()).isNull()
    }

    @Test fun aSnoozedCallComesBackAndNobodyIsTold() {
        val c = call("e", now)
        val later = AlertBook().merge(feed(c), now).wentOff(c.key, true).snooze(c.key, now + 5 * min)
        assertThat(later.ops).isEmpty()
        assertThat(later.calls.single().open).isFalse()
        assertThat(later.merge(feed(c), now + min).next()).isEqualTo(now + 5 * min)
    }

    @Test fun aCardShownOnRequestKeepsItsAlarm() {
        val c = call("e", now + 60 * min)
        val shown = AlertBook().merge(feed(c), now).show(c)
        assertThat(shown.calls.single().open).isTrue()
        assertThat(shown.next()).isEqualTo(c.at)
        // Tomorrow's, past what the feed lists: on screen, no alarm of its own.
        val far = call("far", now + 40 * 60 * min)
        val both = shown.show(far).merge(feed(c), now)
        assertThat(both.calls.map { it.id }).containsExactly("e", "far")
        assertThat(both[far.key]?.state).isEqualTo(QUIET)
        // Notes written meanwhile are not lost to a feed that has none yet.
        assertThat(both.withPrep(c.key, "- ask").merge(feed(c), now)[c.key]?.brief?.str("prep")).isEqualTo("- ask")
    }

    @Test fun aSourceThatFailedKeepsWhatIsKnown() {
        val book = AlertBook().merge(feed(reminder("a", now + min), call("e", now + min)), now)
        assertThat(book.merge(feed(errors = setOf("reminders")), now).alerts.map { it.id }).containsExactly("a")
        assertThat(book.merge(feed(errors = setOf("calls")), now).alerts.map { it.id }).containsExactly("e")
    }

    @Test fun garbageIsAnEmptyBook() {
        assertThat(AlertBook.decode(null)).isEqualTo(AlertBook())
        assertThat(AlertBook.decode("""{"alerts":[{"kind":"X"}]}""")).isEqualTo(AlertBook())
    }
}
