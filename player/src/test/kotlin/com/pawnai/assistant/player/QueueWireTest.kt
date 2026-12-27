package com.pawnai.assistant.player

import com.pawnai.assistant.sdk.RepeatMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** pawnai contracts/voice/player_state.json: what the server sends and what it takes. */
class QueueWireTest {
    private val golden = Json.parseToJsonElement(
        javaClass.classLoader.getResourceAsStream("contracts/voice/player_state.json")!!.bufferedReader().readText(),
    ).jsonObject

    @Test fun `reads the shared queue`() {
        val s = QueueWire.state(golden["playing"]!!.jsonObject)
        assertThat(s.rev).isEqualTo(12)
        assertThat(s.current?.title).isEqualTo("Freddie Freeloader")
        assertThat(s.index).isEqualTo(1)
        assertThat(s.playing).isTrue()
        assertThat(s.holder?.name).startsWith("Chrome")
        assertThat(s.entries[2].chapters.map { it.title }).containsExactly("Intro", "Scheduling")
        assertThat(s.entries[2].resumes).isTrue()
        assertThat(s.entries[3].audio).isFalse()
        assertThat(QueueWire.state(golden["empty"]!!.jsonObject).empty).isTrue()
    }

    @Test fun `survives its own file`() {
        val s = QueueWire.state(golden["playing"]!!.jsonObject).copy(shuffle = true, repeat = RepeatMode.ONE, original = listOf("a", "b"))
        assertThat(QueueWire.state(Json.parseToJsonElement(QueueWire.json(s).toString()).jsonObject)).isEqualTo(s)
    }

    @Test fun `sends the edit the contract describes`() {
        val s = QueueWire.state(golden["playing"]!!.jsonObject)
        val body = QueueEdit.Replace(s.entries.take(2), index = 1, positionS = 84.5).body()
        val expected = JsonObject(golden["edit"]!!.jsonObject - "rev") // ours name keys and items, never places: no rev needed
        assertThat(body).isEqualTo(expected)
        val keys = QueueEdit.Move("here-1", "x").body { if (it == "here-1") "srv" else it }
        assertThat(keys.toString()).isEqualTo("""{"op":"move","key":"srv","before":"x"}""")
    }
}
