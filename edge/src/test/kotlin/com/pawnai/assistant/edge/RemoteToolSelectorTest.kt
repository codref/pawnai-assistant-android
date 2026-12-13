package com.pawnai.assistant.edge

import com.pawnai.assistant.brain.Selection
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
        val call = (parse("""{"intent":"timer.set","duration":"sette minuti"}""") as Selection.Call).invocation
        assertThat(call.intentId).isEqualTo("timer.set")
        assertThat(call.slots["duration"]).isEqualTo(420)
    }

    private fun parse(content: String, said: String = "x") = RemoteToolSelector.parse(content, skills, Lang.IT, said)

    @Test fun parseSaysWhyItRejected() {
        fun why(content: String) = (parse(content) as Selection.None).why
        assertThat(why("""{"intent":"unknown"}""")).isEqualTo("unknown")
        assertThat(why("""{"intent":"clock.time","bogus":1}""")).isEqualTo("clock.time: unexpected bogus")
        assertThat(why("""{"intent":"lights.on"}""")).isEqualTo("no such tool: lights_on")
        assertThat(why("not json")).isEqualTo("not an intent: not json")
    }

    @Test fun aMissingOrGarbledDurationIsFoundInTheWordsOrAskedFor() {
        for (args in listOf("", ""","duration":"boh"""")) {
            val found = parse("""{"intent":"timer.set"$args}""", "fra dieci minuti spegni il forno") as Selection.Call
            assertThat(found.invocation.slots["duration"]).isEqualTo(600)
            val open = parse("""{"intent":"timer.set","name":"pasta"$args}""", "metti un taimer per la pasta") as Selection.Incomplete
            assertThat(open.slot.name).isEqualTo("duration")
            assertThat(open.invocation.slots).isEqualTo(mapOf("name" to "pasta"))
        }
    }

    @Test fun promptHasExamplesAndTheMessageWhatIsGoingOn() {
        assertThat(RemoteToolSelector.systemPrompt(skills)).contains("\"che ora e\"", "\"metti un timer di dieci minuti\"")
        assertThat(RemoteToolSelector.message(" spegnila ", "")).isEqualTo("spegnila")
        assertThat(RemoteToolSelector.message("spegnila", "the radio is playing")).isEqualTo("Now: the radio is playing\nUser: spegnila")
        assertThat(RemoteToolSelector.message("a".repeat(900), "b".repeat(900)).length).isLessThanOrEqualTo(EdgeClient.MAX_INTENT_TEXT)
    }
}
