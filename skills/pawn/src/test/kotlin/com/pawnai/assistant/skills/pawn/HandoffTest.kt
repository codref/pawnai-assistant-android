package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/** "Continua qui" and device ids on voice turns (pawnai docs/VOICE_PROTOCOL.md). */
class HandoffTest {
    private lateinit var server: HttpServer
    private val requests = mutableListOf<Pair<String, String>>() // uri, body
    @Volatile private var active = """{"thread":null}"""

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val uri = ex.requestURI.toString()
            requests += uri to ex.requestBody.readBytes().decodeToString()
            val reply = when {
                uri.startsWith("/v1/pawn/voice/active") -> active
                uri.endsWith("/claim") -> """{"conversation":"voice:laptop1","device_name":"Pixel","from_device":"laptop","last_answer":"Alle nove hai la demo. Poi pranzo.","access":"chat"}"""
                else -> "event: answer\ndata: {\"content\":\"Ok.\",\"controls\":[]}\n\nevent: done\ndata: {}\n\n"
            }.toByteArray()
            ex.sendResponseHeaders(200, reply.size.toLong())
            ex.responseBody.use { it.write(reply) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private class Access : PawnAccess {
        override var unlocked = true
        override fun requestUnlock() {}
        override fun lock() { unlocked = false }
    }
    private val access = Access()

    private fun ctx(id: String = "pixel-1") = FakeSkillContext(
        services = Services.of(
            PawnServerSettings::class to object : PawnServerSettings {
                override val url = "http://127.0.0.1:${server.address.port}"
                override val token = "t"
                override val deviceId = id
            },
            PawnAccess::class to access,
        ),
    )

    private fun call(intent: String) = Invocation("pawn", intent, emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH)

    @Test fun resumeClaimsTheLaptopConversation() = runTest {
        active = """{"thread":{"conversation":"voice:laptop1","device_name":"laptop","last_answer":"Alle nove hai la demo. Poi pranzo."}}"""
        val skill = PawnSkill()
        val r = skill.handle(call("pawn.resume"), ctx())
        assertThat((r.speech as Speech.Text).text).isEqualTo("Riprendo da laptop. Ero rimasto a: Alle nove hai la demo.")
        assertThat(r.floor).isEqualTo(Floor.Hold(PawnSkill.FOLLOW_UP_MS))
        assertThat(skill.conversation).isEqualTo("voice:laptop1")
        assertThat(access.unlocked).isFalse() // full access never travels with a conversation
        assertThat(requests[0].first).isEqualTo("/v1/pawn/voice/active?exclude_device=pixel-1")
        assertThat(requests[1].first).isEqualTo("/v1/pawn/voice/voice:laptop1/claim")
        assertThat(requests[1].second).contains("\"device_id\":\"pixel-1\"")

        skill.converse("e dopo?", ctx())
        assertThat(requests.last().second).contains("\"conversation\":\"voice:laptop1\"").contains("\"device_id\":\"pixel-1\"")
    }

    @Test fun nothingToResume() = runTest {
        val skill = PawnSkill()
        val r = skill.handle(call("pawn.resume"), ctx())
        assertThat((r.speech as Speech.Text).text).contains("Non c'è una conversazione")
        assertThat(skill.conversation).isNull()
    }

    @Test fun unregisteredPhoneSendsNoDeviceId() = runTest {
        val skill = PawnSkill(newId = { "voice:x" })
        skill.converse("ciao", ctx(id = ""))
        assertThat(requests.last().second).doesNotContain("device_id")
    }
}
