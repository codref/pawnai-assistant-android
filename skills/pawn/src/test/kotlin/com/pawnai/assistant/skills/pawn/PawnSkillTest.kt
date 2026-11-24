package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

class PawnSkillTest {
    private lateinit var server: HttpServer
    private val requests = mutableListOf<Pair<String?, String>>()
    @Volatile private var reply = ""

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/pawn/voice") { ex ->
            requests += ex.requestHeaders.getFirst("Authorization") to ex.requestBody.readBytes().decodeToString()
            val bytes = reply.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun settings(url: String = "http://127.0.0.1:${server.address.port}") = object : PawnServerSettings {
        override val url = url
        override val token = "secret"
    }

    private fun ctx(s: PawnServerSettings? = settings()) =
        FakeSkillContext(services = if (s == null) Services() else Services.of(PawnServerSettings::class to s))

    private fun sse(vararg events: Pair<String, String>) = events.joinToString("") { (e, d) -> "event: $e\ndata: $d\n\n" }

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(PawnSkill()), Fixtures.resource("fixtures/pawn.fixtures"))

    @Test fun conversationHoldsTheFloorAndSendsTurns() = runTest {
        val skill = PawnSkill(newId = { "voice:test" })
        val start = skill.handle(Invocation("pawn", "pawn.start", emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH), ctx())
        assertThat(start.floor).isEqualTo(Floor.Hold(PawnSkill.FOLLOW_UP_MS))

        reply = sse("progress" to """{"text":"cerco..."}""", ": keep-alive" to "", "answer" to """{"content":"Ciao Davide!","controls":[]}""", "done" to """{"run_id":"r1"}""")
            .replace("event: : keep-alive\ndata: \n\n", ": keep-alive\n\n")
        val r = skill.converse("come stai?", ctx())
        assertThat((r.speech as Speech.Text).text).isEqualTo("Ciao Davide!")
        assertThat(r.floor).isInstanceOf(Floor.Hold::class.java)
        assertThat(requests.single().first).isEqualTo("Bearer secret")
        assertThat(requests.single().second).contains("\"conversation\":\"voice:test\"").contains("\"message\":\"come stai?\"")
    }

    @Test fun serverCanEndTheConversation() = runTest {
        val skill = PawnSkill()
        reply = sse("answer" to """{"content":"A presto.","controls":["end"]}""", "done" to "{}")
        val r = skill.converse("ciao", ctx())
        assertThat(r.floor).isEqualTo(Floor.Release)
        assertThat(r.endSession).isTrue()
        assertThat(skill.conversation).isNull()
    }

    @Test fun errorsAreSpokenAndGiveUpAfterThree() = runTest {
        val skill = PawnSkill()
        val down = ctx(settings("http://127.0.0.1:1"))
        repeat(2) { assertThat((skill.converse("ciao", down).speech as Speech.Text).text).contains("raggiungere") }
        val third = skill.converse("ciao", down)
        assertThat(third.endSession).isTrue()

        reply = sse("error" to """{"message":"boom"}""")
        assertThat((PawnSkill().converse("ciao", ctx()).speech as Speech.Text).text).contains("raggiungere")
    }

    @Test fun notConfigured() = runTest {
        val r = PawnSkill().converse("ciao", ctx(null))
        assertThat((r.speech as Speech.Text).text).contains("non è configurato")
    }
}
