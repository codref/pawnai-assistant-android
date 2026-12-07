package com.pawnai.assistant.skills.radio

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.skills.timer.TimerSkill
import com.pawnai.assistant.testkit.FakePlayback
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class RadioSkillTest {
    private fun json(name: String): JsonElement = Json.parseToJsonElement(Fixtures.text("tunein/$name"))

    private fun station(id: String, name: String) = """{"type":"audio","item":"station","guide_id":"$id","text":"$name"}"""
    private fun search(vararg stations: String) = Json.parseToJsonElement("""{"head":{"status":"200"},"body":[${stations.joinToString(",")}]}""")
    private fun streams(vararg urls: String) = Json.parseToJsonElement(
        """{"head":{"status":"200"},"body":[${urls.joinToString(",") { """{"url":"$it"}""" }}]}""",
    )
    private fun describe(id: String, location: String) = Json.parseToJsonElement(
        """{"head":{"status":"200"},"body":[{"element":"station","guide_id":"$id","name":"x","location":"$location"}]}""",
    )

    /** URL substring → reply; records every URL fetched. */
    private class FakeWeb(val routes: Map<String, () -> JsonElement>) {
        val fetched = mutableListOf<String>()
        fun fetch(url: String): JsonElement {
            fetched += url
            return routes.entries.firstOrNull { it.key in url }?.value?.invoke() ?: error("no route for $url")
        }
    }

    private class Store(
        override val presets: Map<String, String> = emptyMap(),
        override val defaultStation: String = "",
        override val prefer: List<String> = emptyList(),
        var lastStation: Station? = null,
    ) : RadioStore {
        override fun last() = lastStation
        override fun saveLast(station: Station) { lastStation = station }
    }

    private val player = FakePlayback()
    private val ctx = FakeSkillContext(services = Services.of(PlaybackControl::class to player))
    private fun call(intent: String, slots: Map<String, Any> = emptyMap()) =
        Invocation("radio", intent, slots, Lang.IT, "", Invocation.Source.FAST_PATH)
    private fun said(r: SkillResult) = (r.speech as Speech.Text).text

    @Test fun fixtures() = Fixtures.assertFastPath(
        listOf(RadioSkill(), TimerSkill()), Fixtures.resource("fixtures/radio.fixtures"),
    )

    @Test fun presetNamesNeedNoHint() {
        val skill = RadioSkill(Store(presets = mapOf("Deejay" to "s114685")))
        assertThat(skill.fastMatch("metti deejay", Lang.IT)?.slots).isEqualTo(mapOf("station" to "deejay"))
        assertThat(RadioSkill().fastMatch("metti deejay", Lang.IT)).isNull()
    }

    @Test fun parsesSearchTuneAndDescribe() {
        val hits = TuneIn.parseSearch(json("search_bbc.json"))
        assertThat(hits.map { it.guideId }).containsExactly("s24948", "s24939", "s24940")
        assertThat(hits[0].logo).startsWith("https://")
        assertThat(hits[1].nowPlaying).isEqualTo("Dua Lipa - Houdini")
        assertThat(TuneIn.parseTune(json("tune.json")))
            .containsExactly("https://stream.example.com/bbc2.m3u8", "http://stream.example.com/bbc2.aac")
        val info = TuneIn.parseDescribe(json("describe.json"), "s24940")
        assertThat(info.location).isEqualTo("London, UK")
        assertThat(info.currentArtist).isEqualTo("Oasis")
    }

    @Test fun nameScoreNeedsEveryNumber() {
        assertThat(RadioSkill.nameScore("bbc radio 2", "BBC Radio 1")).isEqualTo(0.0)
        assertThat(RadioSkill.nameScore("bbc radio due", "BBC Radio 2")).isEqualTo(1.0)
        assertThat(RadioSkill.nameScore("bbc radio 2", "BBC World Service West Africa")).isLessThan(RadioSkill.MIN_NAME_SCORE)
        assertThat(RadioSkill.matching("bbc radio 2", TuneIn.parseSearch(json("search_bbc.json"))).map { it.guideId })
            .containsExactly("s24940")
    }

    @Test fun playsTheBestNamedHitAndRemembersIt() = runTest {
        val web = FakeWeb(mapOf("Search.ashx" to { json("search_bbc.json") }, "Tune.ashx" to { json("tune.json") }))
        val store = Store()
        val skill = RadioSkill(store, TuneIn(web::fetch))
        val r = skill.handle(call("radio.play", mapOf("station" to "bbc radio 2")), ctx)
        assertThat(said(r)).isEqualTo("Metto BBC Radio 2.")
        assertThat(player.state.value.stationId).isEqualTo("s24940")
        assertThat(player.radioUrls).hasSize(2)
        assertThat(store.lastStation?.guideId).isEqualTo("s24940")
        assertThat(web.fetched.first()).contains("query=bbc+radio+2").contains("render=json")

        // "accendi la radio" plays the last station again.
        player.stop()
        skill.handle(call("radio.play"), ctx)
        assertThat(player.state.value.title).isEqualTo("BBC Radio 2")
    }

    @Test fun unplayableHitsAreSkippedAndPreferredCountriesGoFirst() = runTest {
        val web = FakeWeb(
            mapOf(
                "Search.ashx" to { search(station("s1", "Virgin Radio UK"), station("s2", "Virgin Radio Italia"), station("s3", "Virgin Radio")) },
                "Describe.ashx?id=s1" to { describe("s1", "London, UK") },
                "Describe.ashx?id=s2" to { describe("s2", "Milano, Italy") },
                "Describe.ashx?id=s3" to { describe("s3", "Dubai") },
                "Tune.ashx?id=s2" to { streams("http://x/notcompatible.mp3") },
                "Tune.ashx" to { streams("https://ok/stream") },
            ),
        )
        val skill = RadioSkill(Store(prefer = listOf("italy")), TuneIn(web::fetch))
        val got = skill.resolve("virgin radio")!!
        // s2 is preferred but geo-blocked: the next hit plays.
        assertThat(got.first.guideId).isEqualTo("s1")
        assertThat(web.fetched.filter { "Tune.ashx" in it }.first()).contains("id=s2")
    }

    @Test fun searchesWithoutTheRadioPrefixWhenNothingMatches() = runTest {
        val web = FakeWeb(
            mapOf(
                "query=radio+pippo" to { search(station("s9", "Something else")) },
                "query=pippo" to { search(station("s7", "Radio Pippo")) },
                "Tune.ashx" to { streams("https://ok/stream") },
            ),
        )
        assertThat(RadioSkill(Store(), TuneIn(web::fetch)).resolve("radio pippo")?.first?.guideId).isEqualTo("s7")
    }

    @Test fun stopInfoAndCancel() = runTest {
        val skill = RadioSkill(Store(), TuneIn({ error("offline") }), player)
        assertThat(said(skill.handle(call("radio.stop"), ctx))).isEqualTo("La radio è già spenta.")
        assertThat(said(skill.handle(call("radio.play", mapOf("station" to "radio x")), ctx))).isEqualTo("TuneIn non risponde.")
        player.playRadio("s1", "Radio Deejay", listOf("https://x"))
        assertThat(skill.active()).isTrue()
        assertThat(said(skill.handle(call("radio.info"), ctx))).isEqualTo("Stai ascoltando Radio Deejay.")
        player.nowPlaying("Vasco — Albachiara")
        assertThat(said(skill.handle(call("radio.info"), ctx))).isEqualTo("Su Radio Deejay: Vasco — Albachiara.")
        assertThat(said(skill.cancel(ctx)!!)).isEqualTo("Radio spenta.")
        assertThat(player.state.value.source).isEqualTo(PlaybackSource.NONE)
    }
}
