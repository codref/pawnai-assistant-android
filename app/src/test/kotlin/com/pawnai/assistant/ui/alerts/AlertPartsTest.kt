package com.pawnai.assistant.ui.alerts

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertPartsTest {
    private val zone = ZoneId.of("Europe/Rome")
    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test fun timesAreSaidByTheirDay() {
        val now = at(28, 23, 50)
        assertEquals("17:00", alertTime(at(28, 17), now, zone))
        assertEquals("tomorrow 00:05", alertTime(at(29, 0, 5), now, zone))
        assertEquals("yesterday 09:00", alertTime(at(27, 9), now, zone))
        assertEquals("Thu 31 Dec 09:00", alertTime(at(31, 9), now, zone))
        assertEquals(at(29, 9), tomorrowMorning(now, zone))
    }

    @Test fun theCountdownTurnsIntoHowLongAgo() {
        val start = at(28, 15)
        assertEquals("in 1 h 5 min", countdown(start, start - 65 * 60_000))
        assertEquals("in 9:41", countdown(start, start - 581_000))
        assertEquals("now", countdown(start, start + 20_000))
        assertEquals("4 min in", countdown(start, start + 4 * 60_000 + 5_000))
    }
}
