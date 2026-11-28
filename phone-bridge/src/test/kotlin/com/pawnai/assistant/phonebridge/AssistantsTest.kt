package com.pawnai.assistant.phonebridge

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/** Presence, wake clips/models and the new live tools (pawnai docs/ASSISTANTS.md). */
class AssistantsTest {
    private data class Req(val method: String, val uri: String, val contentType: String?, val body: ByteArray)

    private lateinit var server: HttpServer
    private val requests = mutableListOf<Req>()
    @Volatile private var reply: ByteArray = "{}".toByteArray()

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += Req(ex.requestMethod, ex.requestURI.toString(), ex.requestHeaders.getFirst("Content-Type"), ex.requestBody.readBytes())
            ex.sendResponseHeaders(200, reply.size.toLong())
            ex.responseBody.use { it.write(reply) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private val client get() = PhoneBridgeClient("http://127.0.0.1:${server.address.port}")

    @Test fun presenceIsActiveInASessionOrCall() {
        assertThat(Presence.of(inSession = true, onCall = false, headset = true, lastWakeAtMs = null).state).isEqualTo(Presence.State.ACTIVE)
        assertThat(Presence.of(inSession = false, onCall = true, headset = false, lastWakeAtMs = null).state).isEqualTo(Presence.State.ACTIVE)
        val idle = Presence.of(inSession = false, onCall = false, headset = false, lastWakeAtMs = 1_764_000_000_000)
        assertThat(idle.state).isEqualTo(Presence.State.IDLE)
        assertThat(idle.toJson()["last_wake_at"]).isEqualTo(JsonPrimitive(1_764_000_000_000))
        assertThat(idle.toJson()["state"]).isEqualTo(JsonPrimitive("idle"))
    }

    @Test fun presencePostsToTheDeviceRoute() {
        client.presence("abc", "tok", Presence(Presence.State.ACTIVE, headset = true))
        val r = requests.single()
        assertThat(r.method).isEqualTo("POST")
        assertThat(r.uri).isEqualTo("/v1/devices/abc/presence")
        assertThat(r.body.decodeToString()).contains("\"state\":\"active\"").contains("\"headset\":true")
    }

    @Test fun registerDeclaresAPhone() {
        reply = """{"device_id":"abc","device_token":"t"}""".toByteArray()
        client.register("shared", "Pixel")
        assertThat(requests.single().body.decodeToString()).contains("\"kind\":\"phone\"")
    }

    @Test fun wakeClipIsMultipartWav() {
        val wav = Wav.pcm16(ShortArray(16_000))
        assertThat(wav.copyOfRange(0, 4).decodeToString()).isEqualTo("RIFF")
        assertThat(wav.copyOfRange(8, 12).decodeToString()).isEqualTo("WAVE")
        assertThat(wav.size).isEqualTo(44 + 32_000)
        client.uploadWakeClip("abc", "tok", WakeClip("confirmed", 0.81f, 1_764_000_000_000, wav))
        val r = requests.single()
        assertThat(r.uri).isEqualTo("/v1/assistants/wake/clips")
        assertThat(r.contentType).startsWith("multipart/form-data; boundary=")
        val text = r.body.decodeToString()
        assertThat(text).contains("name=\"label\"\r\n\r\nconfirmed").contains("name=\"device_id\"\r\n\r\nabc").contains("0.8100")
    }

    @Test fun currentWakeModelParsesOrIsNull() {
        reply = """{"model":{"version":"v2","name":"hey_pawn","sha256":"ab","thresholds":{"wake":0.55}}}""".toByteArray()
        val m = client.currentWakeModel("abc", "tok")!!
        assertThat(m.fileName).isEqualTo("hey_pawn.v2.onnx")
        assertThat(m.wakeThreshold).isEqualTo(0.55f)
        assertThat(requests.last().uri).isEqualTo("/v1/assistants/wake/models/current?device_id=abc")
        reply = """{"model":null}""".toByteArray()
        assertThat(client.currentWakeModel("abc", "tok")).isNull()
        reply = "onnx".toByteArray()
        assertThat(client.downloadWakeModel("abc", "tok", "v2").decodeToString()).isEqualTo("onnx")
    }

    @Test fun accessApproveAlwaysNeedsConfirmation() = runTest {
        var confirms = 0
        val tools = object : PhoneTools {
            override fun available() = LiveTools.all.toSet()
            override suspend fun confirm(command: DeviceCommand, deadlineMs: Long): Boolean { confirms++; return false }
            override suspend fun run(command: DeviceCommand): JsonObject? = null
        }
        // Even if the server forgot to flag it as an action.
        val cmd = DeviceCommand("c1", LiveTools.ACCESS_APPROVE, buildJsonObject { put("requester", "laptop"); put("minutes", "15") }, false, Long.MAX_VALUE)
        val r = CommandRunner(tools) { 0L }.run(cmd)
        assertThat(confirms).isEqualTo(1)
        assertThat(r!!.status).isEqualTo(CommandResult.Status.DENIED)
    }
}
