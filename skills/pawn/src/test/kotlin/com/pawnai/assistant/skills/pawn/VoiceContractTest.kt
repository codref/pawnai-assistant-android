package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Sse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Test

/**
 * pawnai contracts/voice (copied into skill-testkit by pawnai's scripts/sync-contracts.sh — never edit
 * the copy): the golden pawn-server transcripts, read by the same parser the app uses.
 */
class VoiceContractTest {
    private fun resource(path: String) =
        javaClass.classLoader.getResourceAsStream("contracts/voice/$path") ?: error("missing contracts/voice/$path (run sync-contracts.sh)")

    private val cases = Json.parseToJsonElement(resource("cases.json").bufferedReader().readText()).jsonObject

    @Test fun goldenTranscripts() {
        for (c in cases["cases"]!!.jsonArray.map { it.jsonObject }) {
            val file = c["file"]!!.jsonPrimitive.content
            val progress = mutableListOf<String>()
            val reader = resource(file).bufferedReader()
            if (c["error"] != null) {
                assertThatThrownBy { PawnServerClient.readVoiceStream(reader, onProgress = { progress += it }) }
                    .isInstanceOf(PawnServerException::class.java)
                    .hasMessage(c["error"]!!.jsonPrimitive.content)
                continue
            }
            val a = PawnServerClient.readVoiceStream(reader, onProgress = { progress += it })
            val want = c["answer"]!!.jsonObject
            assertThat(progress).describedAs(file).isEqualTo(c["progress"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertThat(a.text).describedAs(file).isEqualTo(want["text"]!!.jsonPrimitive.content)
            assertThat(a.access).describedAs(file).isEqualTo(want["access"]!!.jsonPrimitive.content)
            assertThat(a.controls).describedAs(file).isEqualTo((want["controls"] as JsonArray).map { it.jsonPrimitive.content })
            assertThat(a.display).describedAs(file).isEqualTo(want["display"].nullableString())
            assertThat(a.runId).describedAs(file).isEqualTo(want["run_id"].nullableString())
            assertThat(a.model).describedAs(file).isEqualTo(c["model"].nullableString())
        }
    }

    @Test fun goldenSession() {
        val file = cases["session"]!!.jsonObject["file"]!!.jsonPrimitive.content
        val body = Json.parseToJsonElement(resource(file).bufferedReader().readText()).jsonObject
        val s = PawnServerClient.parseSession(body)
        assertThat(s.conversation).startsWith("voice:")
        assertThat(s.resumed).isTrue()
        assertThat(s.turns).isEqualTo(body["turns"]!!.jsonPrimitive.content.toInt())
        assertThat(s.model).isEqualTo(body["model"]!!.jsonPrimitive.content)
    }

    @Test fun goldenDeviceStream() {
        val spec = cases["device_stream"]!!.jsonObject
        val events = Sse.events(resource(spec["file"]!!.jsonPrimitive.content).bufferedReader()).toList()
        assertThat(events.first().first).isEqualTo("ready")
        val cmds = events.filter { it.first == "cmd" }.flatMap { (it.second["commands"] as JsonArray).map { c -> c.jsonObject } }
        val want = spec["commands"]!!.jsonArray.map { it.jsonObject }
        assertThat(cmds.map { it["id"] to it["tool"] }).isEqualTo(want.map { it["id"] to it["tool"] })
        assertThat(cmds.map { it["args"] }).isEqualTo(want.map { it["args"] })
    }

    private fun kotlinx.serialization.json.JsonElement?.nullableString(): String? =
        if (this == null || this is JsonNull) null else jsonPrimitive.content

}
