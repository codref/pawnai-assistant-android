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

    private class FakeAccess : PawnAccess {
        override var unlocked = false
        var requests = 0
        override fun requestUnlock() { requests++ }
        override fun lock() { unlocked = false }
        var touches = 0
        override fun touch() { touches++ }
    }
    private val access = FakeAccess()

    private fun ctx(s: PawnServerSettings? = settings()) =
        FakeSkillContext(services = if (s == null) Services() else Services.of(PawnServerSettings::class to s, PawnAccess::class to access))

    private fun call(intent: String) = Invocation("pawn", intent, emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH)

    @Test fun unlockAsksThePhoneThenTurnsGoOutAsFull() = runTest {
        val skill = PawnSkill(newId = { "voice:u" })
        val r = skill.handle(call("pawn.unlock"), ctx())
        assertThat(access.requests).isEqualTo(1)
        assertThat(r.floor).isEqualTo(Floor.Hold(PawnSkill.UNLOCK_WAIT_MS))

        reply = sse("answer" to """{"content":"ok","controls":[]}""", "done" to "{}")
        skill.converse("quali sessioni ho?", ctx())
        assertThat(skill.conversation).isEqualTo("voice:u")
        assertThat(requests.last().second).contains("\"access\":\"chat\"") // not verified yet

        access.unlocked = true // the user authenticated on the phone
        skill.converse("quali sessioni ho?", ctx())
        assertThat(requests.last().second).contains("\"access\":\"full\"")
        assertThat((skill.handle(call("pawn.unlock"), ctx()).speech as Speech.Text).text).contains("già sbloccato")
    }

    @Test fun lockByVoiceAndByServerButNotOnConversationEnd() = runTest {
        val skill = PawnSkill()
        access.unlocked = true
        assertThat((skill.handle(call("pawn.lock"), ctx()).speech as Speech.Text).text).contains("bloccato")
        assertThat(access.unlocked).isFalse()

        access.unlocked = true
        reply = sse("answer" to """{"content":"Bloccato.","controls":["lock"]}""", "done" to "{}")
        skill.converse("blocca tutto per favore", ctx())
        assertThat(access.unlocked).isFalse()

        // Ending the conversation or the floor timing out keeps access: only idle time closes it.
        access.unlocked = true
        skill.handle(call("pawn.end"), ctx())
        assertThat(access.unlocked).isTrue()
        skill.release()
        assertThat(access.unlocked).isTrue()
    }

    @Test fun fullTurnsKeepAccessAlive() = runTest {
        val skill = PawnSkill(newId = { "voice:t" })
        reply = sse("answer" to """{"content":"ok","controls":[]}""", "done" to "{}")
        skill.converse("ciao", ctx())
        assertThat(access.touches).isEqualTo(0) // chat turns don't touch a locked access
        access.unlocked = true
        skill.converse("quali sessioni ho?", ctx())
        assertThat(access.touches).isEqualTo(1)
    }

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

    @Test fun displayGoesToTheScreenAndToolTrailsAreNeverSpoken() = runTest {
        val skill = PawnSkill()
        reply = sse("answer" to """{"content":"Hai tre sessioni.","display":"- demo: 1h 02m","controls":[]}""", "done" to "{}")
        val r = skill.converse("che sessioni ho?", ctx())
        assertThat((r.speech as Speech.Text).text).isEqualTo("Hai tre sessioni.")
        assertThat(r.card).isEqualTo(com.pawnai.assistant.sdk.Card.Message("Pawn", "- demo: 1h 02m"))

        reply = sse("answer" to """{"content":"[tool] sessions_list → Found 3 session(s): demo segments: 540","controls":[]}""", "done" to "{}")
        val trail = skill.converse("analizza l'ultima sessione", ctx())
        assertThat((trail.speech as Speech.Text).text).doesNotContain("[tool]").contains("schermo")
        assertThat((trail.card as com.pawnai.assistant.sdk.Card.Message).body).contains("sessions_list")
    }

    @Test fun readSpeaksTheLastDisplayAndKeepsTheConversation() = runTest {
        val skill = PawnSkill()
        val none = skill.handle(call("pawn.read"), ctx())
        assertThat((none.speech as Speech.Text).text).isEqualTo("Non c'è altro da leggere.")

        reply = sse("answer" to """{"content":"Hai due sessioni.","display":"| nome | durata |\n|---|---|\n| demo | **1h** |\n\n- [standup](https://x.y) oggi","controls":[]}""", "done" to "{}")
        skill.converse("che sessioni ho?", ctx())
        val r = skill.handle(call("pawn.read"), ctx())
        assertThat((r.speech as Speech.Text).text).isEqualTo("nome, durata. demo, 1h. standup oggi.")
        assertThat(r.floor).isEqualTo(Floor.Hold(PawnSkill.FOLLOW_UP_MS))
    }

    @Test fun serverCanEndTheConversation() = runTest {
        val skill = PawnSkill()
        reply = sse("answer" to """{"content":"A presto.","controls":["end"]}""", "done" to "{}")
        val r = skill.converse("ciao", ctx())
        assertThat(r.floor).isEqualTo(Floor.Release)
        assertThat(r.endSession).isTrue()
        // The session rolls on: the next wake continues the same conversation.
        val conv = skill.conversation
        assertThat(conv).isNotNull()
        reply = sse("answer" to """{"content":"Eccomi.","controls":[]}""", "done" to "{}")
        skill.converse("ci sei?", ctx())
        assertThat(requests.last().second).contains("\"conversation\":\"$conv\"")
    }

    @Test fun registeredPhoneUsesTheServerSessionAndCanStartOver() = runTest {
        val sessions = mutableListOf<String>()
        var next = "voice:pixel:1"
        server.createContext("/v1/pawn/voice/session") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            sessions += body
            if ("\"new\":true" in body) next = "voice:pixel:2"
            val bytes = """{"conversation":"$next","resumed":true,"turns":3,"model":"groq@fast"}""".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        val registered = object : PawnServerSettings {
            override val url = "http://127.0.0.1:${server.address.port}"
            override val token = "secret"
            override val deviceId = "pixel"
            override val model = "groq@fast"
        }
        val skill = PawnSkill(newId = { error("must use the server session") })
        reply = sse("answer" to """{"content":"Ok.","controls":[]}""", "done" to """{"model":"groq@fast"}""")
        skill.converse("ciao", ctx(registered))
        skill.converse("e poi?", ctx(registered))
        assertThat(sessions).hasSize(1) // asked once per wake, not per turn
        assertThat(requests.last().second).contains("\"conversation\":\"voice:pixel:1\"").contains("\"model\":\"groq@fast\"")
        assertThat(skill.serverModel).isEqualTo("groq@fast")

        skill.release() // floor timed out: the next wake asks again (server resumes)
        skill.converse("ancora", ctx(registered))
        assertThat(sessions).hasSize(2)

        val r = skill.handle(call("pawn.new"), ctx(registered))
        assertThat((r.speech as Speech.Text).text).contains("nuova conversazione")
        assertThat(sessions.last()).contains("\"new\":true")
        skill.converse("di cosa parliamo?", ctx(registered))
        assertThat(requests.last().second).contains("\"conversation\":\"voice:pixel:2\"")
    }

    @Test fun unreachableServerDeclinesAndTripsTheBreaker() = runTest {
        val skill = PawnSkill()
        val down = ctx(settings("http://127.0.0.1:1"))
        assertThat(skill.unavailable(down)).isNull()
        assertThat(skill.tryConverse("ciao", down)).isNull()
        assertThat(skill.unavailable(down)).contains("retrying")
        assertThat(skill.unavailable(ctx())).isNull() // another server URL is not affected
        assertThat(skill.unavailable(ctx(null))).isEqualTo("no server configured")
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
