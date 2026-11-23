package com.pawnai.assistant.skills.clock

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.testkit.Fixtures
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class ClockSkillTest {
    @Test fun fixtures() = Fixtures.assertFastPath(listOf(ClockSkill()), Fixtures.resource("fixtures/clock.fixtures"))

    @Test fun speaksItalianTime() {
        assertThat(ClockSkill.speakTime(LocalTime.of(14, 5), Lang.IT)).isEqualTo("Sono le 14 e 5.")
        assertThat(ClockSkill.speakTime(LocalTime.of(1, 0), Lang.IT)).isEqualTo("È l'una.")
        assertThat(ClockSkill.speakTime(LocalTime.of(12, 0), Lang.IT)).isEqualTo("È mezzogiorno.")
        assertThat(ClockSkill.speakTime(LocalTime.of(0, 0), Lang.IT)).isEqualTo("È mezzanotte.")
    }

    @Test fun speaksEnglishTime() {
        assertThat(ClockSkill.speakTime(LocalTime.of(14, 5), Lang.EN)).isEqualTo("It's 2:05 PM.")
        assertThat(ClockSkill.speakTime(LocalTime.of(0, 0), Lang.EN)).isEqualTo("It's 12 AM.")
    }

    @Test fun speaksDates() {
        val d = LocalDate.of(2026, 11, 23)
        assertThat(ClockSkill.speakDate(d, Lang.IT)).isEqualTo("Oggi è lunedì 23 novembre 2026.")
        assertThat(ClockSkill.speakDate(d, Lang.EN)).isEqualTo("Today is Monday, November 23, 2026.")
    }
}
