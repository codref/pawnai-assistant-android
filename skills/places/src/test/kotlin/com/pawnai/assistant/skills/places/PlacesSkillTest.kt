package com.pawnai.assistant.skills.places

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.PlaceKind
import com.pawnai.assistant.sdk.PlaceMark
import com.pawnai.assistant.sdk.PlaceRelative
import com.pawnai.assistant.sdk.SensorControl
import com.pawnai.assistant.sdk.SensorException
import com.pawnai.assistant.sdk.SensorSummary
import com.pawnai.assistant.sdk.PlaceStat
import com.pawnai.assistant.sdk.StatsRange
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.skills.pawn.NoteSkill
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class PlacesSkillTest {
    private class FakeSensors(private val now: Long) : SensorControl {
        override var enabled = false
        val marks = mutableListOf<PlaceMark>()
        val revealed = mutableListOf<PlaceMark>()
        var fix = true
        var address: String? = "Via Roma 12, Milano"
        var here: Pair<Double, Double>? = 45.4642 to 9.1900
        var permission = true
        override suspend fun setEnabled(on: Boolean) {
            if (!permission) throw SensorException(SensorException.Reason.NO_PERMISSION)
            enabled = on
        }
        override suspend fun mark(kind: PlaceKind, label: String?): PlaceMark {
            if (!permission) throw SensorException(SensorException.Reason.NO_PERMISSION)
            if (!fix) throw SensorException(SensorException.Reason.NO_FIX)
            return PlaceMark(marks.size + 1L, kind, label, now - 2 * 3_600_000L, 45.4642, 9.1900, 8f, address).also { marks += it }
        }
        override fun lastMark(kind: PlaceKind, label: String?) =
            marks.lastOrNull { it.kind == kind && (label == null || it.label.equals(label, ignoreCase = true)) }
        override suspend fun relative(mark: PlaceMark): PlaceRelative {
            val h = here ?: return PlaceRelative(mark, null, null)
            // 350 m south-west of the mark: the mark is north-east of us.
            return if (h.first == mark.lat) PlaceRelative(mark, 5.0, 0.0) else PlaceRelative(mark, 352.0, 45.0)
        }
        override fun reveal(mark: PlaceMark) { revealed += mark }
        var summary: SensorSummary? = null
        override suspend fun summary(range: StatsRange) = summary?.copy(range = range)
    }

    private val ctx = FakeSkillContext()
    private val sensors = FakeSensors(ctx.clock.millis())
    private val skill = PlacesSkill()
    private val ctxWith = FakeSkillContext(services = Services.of(SensorControl::class to sensors))
    private fun said(r: SkillResult) = (r.speech as Speech.Text).text
    private suspend fun run(intent: String, slots: Map<String, Any> = emptyMap(), lang: Lang = Lang.IT) =
        skill.handle(Invocation("places", intent, slots, lang, "", Invocation.Source.FAST_PATH), if (lang == Lang.IT) ctxWith else FakeSkillContext(lang = Lang.EN, services = Services.of(SensorControl::class to sensors)))
    private suspend fun say(intent: String, slots: Map<String, Any> = emptyMap(), lang: Lang = Lang.IT) = said(run(intent, slots, lang))

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(skill, NoteSkill()), Fixtures.resource("fixtures/places.fixtures"))

    @Test fun parkAndFind() = runTest {
        assertThat(say("places.find_car")).startsWith("Non ho segnato nessun parcheggio.")
        assertThat(say("places.park")).isEqualTo("Segnato: hai parcheggiato in Via Roma 12, Milano.")
        sensors.here = 45.46 to 9.18
        val r = run("places.find_car")
        assertThat(said(r)).isEqualTo("La macchina è a 350 metri verso nord-est, in Via Roma 12, Milano. L'hai lasciata 2 ore fa.")
        assertThat((r.card as Card.Message).body).contains("45.46420, 9.19000").contains("350 metri")
            .contains("```pawn-block\n{\"type\":\"map\",\"points\":[{\"lat\":45.464200,\"lon\":9.190000,\"label\":\"Parcheggio\",\"kind\":\"parking\"}]}\n```")
        assertThat(sensors.revealed).hasSize(1)
        assertThat(say("places.find_car", lang = Lang.EN)).isEqualTo("The car is 350 metres north-east, at Via Roma 12, Milano. You left it 2 hours ago.")
        sensors.here = 45.4642 to 9.19
        assertThat(say("places.find_car")).startsWith("La macchina è qui vicino, a meno di 30 metri")
        sensors.here = null; sensors.address = null
        say("places.park")
        assertThat(say("places.find_car")).isEqualTo("Non so dove sei adesso, ma ti mando la posizione sul telefono. L'hai lasciata 2 ore fa.")
    }

    @Test fun namedPlaces() = runTest {
        assertThat(say("places.mark", mapOf("label" to "palestra"))).isEqualTo("Ricorderò palestra: Via Roma 12, Milano.")
        sensors.here = 45.46 to 9.18
        assertThat(say("places.find", mapOf("label" to "Palestra"))).startsWith("palestra è a 350 metri verso nord-est")
        assertThat(say("places.find", mapOf("label" to "ufficio"))).isEqualTo("Non ho nessun posto chiamato ufficio.")
    }

    @Test fun failuresAndSwitch() = runTest {
        sensors.fix = false
        assertThat(say("places.park")).startsWith("Non riesco a trovare la posizione")
        assertThat(say("places.tracking", mapOf("action" to "on"))).startsWith("Registrazione dei sensori attiva")
        assertThat(sensors.enabled).isTrue()
        sensors.permission = false
        assertThat(say("places.tracking", mapOf("action" to "off"))).startsWith("Non ho il permesso")
        assertThat(said(PlacesSkill().handle(Invocation("places", "places.park", emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH), ctx)))
            .isEqualTo("Qui non ho accesso alla posizione.")
    }

    @Test fun wording() {
        assertThat(PlacesSkill.distance(1_240.0, true)).isEqualTo("1,2 chilometri")
        assertThat(PlacesSkill.distance(1_020.0, false)).isEqualTo("one kilometre")
        assertThat(PlacesSkill.distance(3.0, true)).isEqualTo("10 metri")
        assertThat(PlacesSkill.ago(26 * 3_600_000L, true)).isEqualTo("ieri")
        assertThat(PlacesSkill.compass(200.0, false)).isEqualTo("south")
    }

    @Test fun statsAndTopPlaces() = runTest {
        sensors.enabled = true
        sensors.summary = SensorSummary(StatsRange.TODAY, 0, 0, 0, 0.0, null, 0, 0, emptyList())
        assertThat(say("places.stats")).isEqualTo("Non ho ancora dati per oggi.")
        sensors.summary = SensorSummary(
            StatsRange.TODAY, 0, 0, 400, 3_140.0, 5_240, 42 * 60_000L, 20 * 60_000L,
            listOf(
                PlaceStat(null, "Via Roma 12, Milano", 45.0, 9.0, 9 * 3_600_000L, 1, home = true),
                PlaceStat("palestra", null, 45.1, 9.1, 65 * 60_000L, 2),
            ),
        )
        assertThat(say("places.stats", mapOf("range" to "week")))
            .isEqualTo("Negli ultimi 7 giorni hai percorso 3,1 chilometri e fatto 5240 passi. A piedi 42 minuti, in auto 20 minuti.")
        assertThat(say("places.stats", lang = Lang.EN))
            .isEqualTo("Today you travelled 3.1 kilometres and took 5240 steps. 42 minutes on foot, 20 minutes in a vehicle.")
        assertThat(say("places.top", mapOf("range" to "yesterday")))
            .isEqualTo("Il posto dove hai passato più tempo ieri è casa: 9 ore. Poi palestra: un'ora e 5 minuti in 2 visite.")
        assertThat(say("places.top", lang = Lang.EN))
            .isEqualTo("Today, you spent the most time at home: 9 hours. Then palestra: 1 hour 5 minutes over 2 visits.")
        sensors.enabled = false
        sensors.summary = SensorSummary(StatsRange.TODAY, 0, 0, 0, 0.0, null, 0, 0, emptyList())
        assertThat(say("places.top")).contains("spenta")
    }
}
