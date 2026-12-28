package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.PawnHttp
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class InsightsContractTest {
    @Test fun readsTheSharedContract() {
        val o = PawnHttp.parse(javaClass.getResource("/contracts/live/insights.json")!!.readText())
        val got = PawnServerClient.parseInsights(o["response"] as JsonObject)
        assertThat(got.topics).containsExactly("budget", "rilascio")
        assertThat(got.cards.map { it.kind }).containsExactly("commitment", "question")
        assertThat(got.cards[0].quote).isEqualTo("Bob manda la checklist a tutti entro giovedì")
        assertThat(got.summary).startsWith("Rilascio venerdì mattina")
    }
}
