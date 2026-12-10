package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class RemoteToolSelectorTest {
    private val skills = listOf(ClockSkill(), TimerSkill())

    @Test fun schemaHasOneBranchPerExposedIntentPlusUnknown() {
        val anyOf = RemoteToolSelector.schema(skills)["anyOf"]!!.jsonArray
        val consts = anyOf.map { it.jsonObject["properties"]!!.jsonObject["intent"]!!.jsonObject["const"].toString().trim('"') }
        assertThat(consts).contains("clock.time", "timer.set", "unknown")
        assertThat(RemoteToolSelector.systemPrompt(skills)).contains("- timer.set:").contains("duration")
    }

    @Test fun parseValidatesSlotsLikeTheOnDeviceModel() {
        val call = RemoteToolSelector.parse("""{"intent":"timer.set","duration":"sette minuti"}""", skills, Lang.IT, "x")
        assertThat(call!!.intentId).isEqualTo("timer.set")
        assertThat(call.slots["duration"]).isEqualTo(420)
        assertThat(RemoteToolSelector.parse("""{"intent":"unknown"}""", skills, Lang.IT, "x")).isNull()
        assertThat(RemoteToolSelector.parse("""{"intent":"timer.set","duration":"boh"}""", skills, Lang.IT, "x")).isNull()
        assertThat(RemoteToolSelector.parse("""{"intent":"clock.time","bogus":1}""", skills, Lang.IT, "x")).isNull()
        assertThat(RemoteToolSelector.parse("not json", skills, Lang.IT, "x")).isNull()
    }

    @Test fun parseSaysWhyItRejected() {
        fun why(content: String): String? {
            var why: String? = null
            RemoteToolSelector.parse(content, skills, Lang.IT, "x") { why = it }
            return why
        }
        assertThat(why("""{"intent":"unknown"}""")).isEqualTo("unknown")
        assertThat(why("""{"intent":"timer.set"}""")).isEqualTo("timer.set: missing duration")
        assertThat(why("""{"intent":"timer.set","duration":"boh"}""")).isEqualTo("timer.set: bad duration \"boh\"")
        assertThat(why("""{"intent":"clock.time","bogus":1}""")).isEqualTo("clock.time: unexpected bogus")
        assertThat(why("not json")).isEqualTo("not an intent: not json")
        assertThat(why("""{"intent":"clock.time"}""")).isNull()
    }
}
