package com.pawnai.assistant.sdk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class ToolSchemasTest {
    private val skill = object : Skill {
        override val manifest = SkillManifest("timer", mapOf(Lang.EN to "Timer"))
        override val intents = listOf(
            intent("timer.set") {
                description = "Start a countdown timer"
                slot("duration", SlotType.Duration(), "How long")
                phrases(Lang.EN, "timer {duration}")
            },
            intent("timer.hidden") {
                description = "Not for the LLM"
                exposeToLlm = false
                phrases(Lang.EN, "hidden")
            },
        )
        override suspend fun handle(call: Invocation, ctx: SkillContext) = SkillResult.Silent
    }

    @Test fun generatesFunctionSchemas() {
        val tools = ToolSchemas.forSkills(listOf(skill))
        assertThat(tools).hasSize(1)
        val expected = Json.parseToJsonElement(
            """{"name":"timer_set","description":"Start a countdown timer","parameters":{"type":"object",
               "properties":{"duration":{"type":"string","description":"How long, copied as the user said it (e.g. \"7 minuti\", \"un'ora e mezza\", \"ten minutes\")"}},
               "required":["duration"]}}""",
        )
        assertThat(tools[0]).isEqualTo(expected)
    }

    private fun args(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test fun decodesAndValidatesCalls() {
        val ok = ToolSchemas.decode(listOf(skill), "timer_set", args("""{"duration":300}"""), Lang.EN, "x")!!
        assertThat(ok.slots).isEqualTo(mapOf("duration" to 300))
        assertThat(ok.source).isEqualTo(Invocation.Source.TOOL_CALL)
        val spoken = ToolSchemas.decode(listOf(skill), "timer_set", args("""{"duration":"sette minuti"}"""), Lang.IT, "x")!!
        assertThat(spoken.slots).isEqualTo(mapOf("duration" to 420))
        val english = ToolSchemas.decode(listOf(skill), "timer_set", args("""{"duration":"a quarter of an hour"}"""), Lang.IT, "x")!!
        assertThat(english.slots).isEqualTo(mapOf("duration" to 900))
        assertThat(ToolSchemas.decode(listOf(skill), "timer_set", args("""{"duration":-1}"""), Lang.EN, "x")).isNull()
        assertThat(ToolSchemas.decode(listOf(skill), "timer_set", args("""{}"""), Lang.EN, "x")).isNull()
        assertThat(ToolSchemas.decode(listOf(skill), "timer_set", args("""{"duration":5,"x":1}"""), Lang.EN, "x")).isNull()
        assertThat(ToolSchemas.decode(listOf(skill), "timer_hidden", args("""{}"""), Lang.EN, "x")).isNull()
    }
}
