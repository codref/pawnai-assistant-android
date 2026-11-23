package com.pawnai.assistant.sdk

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Test

class MatcherTest {
    private class TestSkill(override val intents: List<IntentSpec>) : Skill {
        override val manifest = SkillManifest("t", mapOf(Lang.EN to "Test"))
        override suspend fun handle(call: Invocation, ctx: SkillContext) = SkillResult.Silent
    }

    private val color = SlotType.Choice(mapOf("red" to listOf("rosso", "rossa"), "blue" to listOf("blu")))
    private val skill = TestSkill(listOf(
        intent("t.paint") {
            description = "Paint"
            slot("color", color, "Colour")
            slot("count", SlotType.Integer(1, 10), "How many", required = false)
            phrases(Lang.IT, "(dipingi|colora) [di] {color}", "colora {count} muri [di] {color}")
        },
        intent("t.hello") {
            description = "Hello"
            phrases(Lang.IT, "ciao [a tutti]", "buongiorno")
        },
    ))
    private val matcher = IntentMatcher(listOf(skill))

    @Test fun matchesSlotsAndOptionals() {
        val m = matcher.match("Colora di ROSSO!", Lang.IT)!!
        assertThat(m.intent.id).isEqualTo("t.paint")
        assertThat(m.slots).isEqualTo(mapOf("color" to "red"))
        val m2 = matcher.match("colora tre muri di blu", Lang.IT)!!
        assertThat(m2.slots).isEqualTo(mapOf("count" to 3, "color" to "blue"))
    }

    @Test fun rejectsUnparseableSlot() {
        assertThat(matcher.match("colora di verde", Lang.IT)).isNull()
    }

    @Test fun stripsFillersAndFuzzyMatches() {
        assertThat(matcher.match("hey pawn ciao a tutti", Lang.IT)!!.intent.id).isEqualTo("t.hello")
        val fuzzy = matcher.match("buongiormo", Lang.IT)!!
        assertThat(fuzzy.fuzzy).isTrue()
        assertThat(fuzzy.intent.id).isEqualTo("t.hello")
    }

    @Test fun languageIsolation() {
        assertThat(matcher.match("ciao", Lang.EN)).isNull()
    }

    @Test fun invalidTemplatesFailFast() {
        assertThatThrownBy {
            intent("t.bad") { description = "x"; phrases(Lang.EN, "hello {nobody}") }
        }.hasMessageContaining("unknown slot")
        assertThatThrownBy {
            intent("t.bad") {
                description = "x"; slot("n", SlotType.Integer(), "n"); phrases(Lang.EN, "hello")
            }
        }.hasMessageContaining("required slot")
        assertThatThrownBy {
            intent("t.bad") { description = "x"; phrases(Lang.EN, "hello [world") }
        }.hasMessageContaining("missing ']'")
    }

    @Test fun registryEnforcesNamespaces() {
        assertThatThrownBy {
            SkillRegistry(listOf(TestSkill(listOf(intent("other.x") { description = "x"; phrases(Lang.EN, "x") }))))
        }.hasMessageContaining("prefixed")
    }
}
