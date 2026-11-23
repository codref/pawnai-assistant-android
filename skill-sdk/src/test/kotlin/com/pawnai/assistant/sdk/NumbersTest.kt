package com.pawnai.assistant.sdk

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class NumbersTest {
    @Test fun italianWords() {
        val cases = mapOf(
            "uno" to 1, "tre" to 3, "diciassette" to 17, "venti" to 20, "ventitre" to 23, "ventuno" to 21,
            "trentotto" to 38, "novantanove" to 99, "cento" to 100, "centoventi" to 120, "trecento" to 300,
            "mille" to 1000, "milleduecento" to 1200, "duemila" to 2000, "duemilacinquecento" to 2500,
        )
        cases.forEach { (w, v) -> assertThat(Numbers.italianWord(w)).describedAs(w).isEqualTo(v) }
        assertThat(Numbers.italianWord("gatto")).isNull()
    }

    @Test fun wholeNumbers() {
        assertThat(Numbers.parseWhole("venti cinque", Lang.IT)).isEqualTo(25)
        assertThat(Numbers.parseWhole("42", Lang.IT)).isEqualTo(42)
        assertThat(Numbers.parseWhole("twenty-five", Lang.EN)).isEqualTo(25)
        assertThat(Numbers.parseWhole("two hundred and five", Lang.EN)).isEqualTo(205)
        assertThat(Numbers.parseWhole("one thousand two hundred", Lang.EN)).isEqualTo(1200)
        assertThat(Numbers.parseWhole("five cats", Lang.EN)).isNull()
    }

    @Test fun italianDurations() {
        val cases = mapOf(
            "5 minuti" to 300, "cinque minuti" to 300, "un minuto" to 60, "un'ora" to 3600,
            "un'ora e mezza" to 5400, "1 ora e 30" to 5400, "mezz'ora" to 1800, "un quarto d'ora" to 900,
            "2 minuti e 30 secondi" to 150, "un minuto e mezzo" to 90, "dieci" to 600, "ventitré secondi" to 23,
            "tre quarti d'ora" to 2700,
        )
        cases.forEach { (t, v) -> assertThat(Numbers.parseDuration(t, Lang.IT)).describedAs(t).isEqualTo(v) }
    }

    @Test fun englishDurations() {
        val cases = mapOf(
            "5 minutes" to 300, "five minute" to 300, "an hour" to 3600, "an hour and a half" to 5400,
            "half an hour" to 1800, "two minutes and thirty seconds" to 150, "a quarter of an hour" to 900,
            "90 seconds" to 90, "twenty five minutes" to 1500,
        )
        cases.forEach { (t, v) -> assertThat(Numbers.parseDuration(t, Lang.EN)).describedAs(t).isEqualTo(v) }
    }

    @Test fun rejectsGarbageDurations() {
        assertThat(Numbers.parseDuration("cinque gatti", Lang.IT)).isNull()
        assertThat(Numbers.parseDuration("", Lang.IT)).isNull()
        assertThat(Numbers.parseDuration("zero minuti", Lang.IT)).isNull()
    }

    @Test fun speaksDurations() {
        assertThat(Durations.speak(300, Lang.IT)).isEqualTo("5 minuti")
        assertThat(Durations.speak(5400, Lang.IT)).isEqualTo("un'ora e 30 minuti")
        assertThat(Durations.speak(3661, Lang.EN)).isEqualTo("an hour, a minute and a second")
    }
}
