package com.pawnai.assistant.edge

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Golden replay of pawnai contracts/edge through [EdgeClient]. */
class EdgeClientTest {
    private fun resource(name: String) =
        EdgeClientTest::class.java.classLoader.getResourceAsStream("contracts/edge/$name")!!.readBytes().decodeToString()
    private fun json(name: String) = Json.parseToJsonElement(resource(name)).jsonObject
    private val cases = json("cases.json")

    private lateinit var server: HttpServer
    private val bodies = mutableMapOf<String, String>()
    private val headers = mutableMapOf<String, String?>()
    private val routes = mutableMapOf<String, Triple<Int, String, String>>() // path → (status, type, body)

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            bodies[path] = ex.requestBody.readBytes().decodeToString()
            headers[path] = ex.requestHeaders.getFirst("Authorization")
            val (status, type, body) = routes[path] ?: Triple(404, "text/plain", "not found")
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun client() = EdgeClient("http://127.0.0.1:${server.address.port}", "secret")

    @Test fun phraseStreamsPieces() = runTest {
        val case = cases["phrase"]!!.jsonArray.map { it.jsonObject }
        for (c in case) {
            routes["/v1/pawn/edge/phrase"] = Triple(200, "text/event-stream", resource(c["file"]!!.jsonPrimitive.content))
            val error = c["error"]?.jsonPrimitive?.content
            val flow = client().phrase(listOf(ChatMessage("user", "ciao")), temperature = 0.6, maxTokens = 60, model = "ollama@gemma3:4b")
            if (error == null) {
                val pieces = flow.toList()
                assertThat(pieces).isEqualTo(c["pieces"]!!.jsonArray.map { it.jsonPrimitive.content })
                assertThat(pieces.joinToString("")).isEqualTo(c["text"]!!.jsonPrimitive.content)
            } else {
                assertThatThrownBy { runBlocking { flow.toList() } }
                    .isInstanceOf(EdgeException::class.java).hasMessageContaining(error)
            }
        }
        val sent = Json.parseToJsonElement(bodies.getValue("/v1/pawn/edge/phrase")).jsonObject
        assertThat(sent["max_tokens"]!!.jsonPrimitive.content).isEqualTo("60")
        assertThat(sent["model"]!!.jsonPrimitive.content).isEqualTo("ollama@gemma3:4b")
        assertThat(headers["/v1/pawn/edge/phrase"]).isEqualTo("Bearer secret")
    }

    @Test fun intentReturnsTheObjectAsText() {
        val spec = json("intent.json")
        val req = spec["request"]!!.jsonObject
        routes["/v1/pawn/edge/intent"] = Triple(200, "application/json", spec["response"].toString())
        val r = client().intent(req["system"]!!.jsonPrimitive.content, req["text"]!!.jsonPrimitive.content, req["schema"]!!.jsonObject, "ollama@gemma3:1b")
        val content = Json.parseToJsonElement(r.content).jsonObject
        val want = cases["intent"]!!.jsonObject
        assertThat(content["intent"]!!.jsonPrimitive.content).isEqualTo(want["intent"]!!.jsonPrimitive.content)
        assertThat(content["room"]!!.jsonPrimitive.content).isEqualTo("cucina")
        assertThat(r.model).isEqualTo("ollama@gemma3:1b")
        val sent = Json.parseToJsonElement(bodies.getValue("/v1/pawn/edge/intent")).jsonObject
        assertThat(sent["schema"]).isEqualTo(req["schema"])
    }

    @Test fun intentErrors() {
        val spec = json("intent.json")
        val unknown = spec["unknown_model"]!!.jsonObject
        routes["/v1/pawn/edge/intent"] = Triple(422, "application/json", """{"detail": ${unknown["detail"]}}""")
        assertThatThrownBy { client().intent("s", "t", JsonObject(emptyMap()), "ollama@nope") }
            .isInstanceOfSatisfying(EdgeException::class.java) { e ->
                assertThat(e.status).isEqualTo(422); assertThat(e.unreachable).isFalse()
                assertThat(e.message).contains("unknown model 'ollama@nope'")
            }
        routes["/v1/pawn/edge/intent"] = Triple(200, "application/json", """{"content": {}, "model": "m"}""")
        assertThatThrownBy { client().intent("s", "t", JsonObject(emptyMap())) }.hasMessageContaining("empty intent")
        routes.remove("/v1/pawn/edge/intent") // an older server: 404 = unreachable
        assertThatThrownBy { client().intent("s", "t", JsonObject(emptyMap())) }
            .isInstanceOfSatisfying(EdgeException::class.java) { assertThat(it.unreachable).isTrue() }
    }

    @Test fun asrSendsTheFormAndReadsTheLanguage() {
        val spec = json("asr.json")
        val multi = spec["multilingual"]!!.jsonObject
        routes["/v1/pawn/edge/asr"] = Triple(200, "application/json", multi["response"].toString())
        val form = multi["form"]!!.jsonObject
        val r = client().asr(
            byteArrayOf(1, 2, 3), model = form["model"]!!.jsonPrimitive.content,
            languages = form["languages"]!!.jsonPrimitive.content.split(","),
            prompts = form["prompts"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content },
        )
        assertThat(r.text).isEqualTo("what time is it")
        assertThat(r.language).isEqualTo("en")
        assertThat(r.languageProb).isEqualTo(0.91)
        val body = bodies.getValue("/v1/pawn/edge/asr")
        assertThat(body).contains("name=\"languages\"\r\n\r\nit,en,fr").contains("filename=\"utt.wav\"").doesNotContain("name=\"language\"\r\n")

        routes["/v1/pawn/edge/asr"] = Triple(200, "application/json", spec["response"].toString())
        val single = client().asr(byteArrayOf(0), language = "it", prompt = "luce, cucina, timer")
        assertThat(single.text).isEqualTo("accendi la luce in cucina")
        assertThat(single.language).isNull()
    }

    @Test fun warmAndModels() {
        val spec = json("warm.json")
        routes["/v1/pawn/edge/warm"] = Triple(200, "application/json", spec["response"].toString())
        val req = spec["request"]!!.jsonObject
        val parts = client().warm(
            req["parts"]!!.jsonArray.map { it.jsonPrimitive.content },
            req["models"]!!.jsonArray.map { it.jsonPrimitive.content } + "", req["asr_model"]!!.jsonPrimitive.content,
        )
        assertThat(parts).containsExactly("llm", "tts", "asr")
        val sent = Json.parseToJsonElement(bodies.getValue("/v1/pawn/edge/warm")).jsonObject
        assertThat(sent["models"] as JsonArray).hasSize(2)

        routes["/v1/pawn/models"] = Triple(200, "application/json",
            """{"default":"groq@fast","background":"ollama@gemma3:4b","models":[{"id":"groq@fast","provider":"groq"},{"id":"ollama@gemma3:4b"}]}""")
        val m = client().models()
        assertThat(m.background).isEqualTo("ollama@gemma3:4b")
        assertThat(m.models.map { it.id }).containsExactly("groq@fast", "ollama@gemma3:4b")
    }

    @Test fun asrModels() {
        routes["/v1/pawn/edge/asr/models"] = Triple(200, "application/json",
            """{"default":"small","models":[
              {"id":"small","label":"faster-whisper/small","detects_language":true,"server_engine":false},
              {"id":"parakeet","label":"nvidia/parakeet-tdt-0.6b-v3","detects_language":false,"server_engine":true},
              {"id":"future"},{"label":"no id"}]}""")
        val m = client().asrModels()
        assertThat(m.default).isEqualTo("small")
        assertThat(m.models.map { it.id }).containsExactly("small", "parakeet", "future")
        assertThat(m.models[1]).isEqualTo(EdgeAsrModel("parakeet", "nvidia/parakeet-tdt-0.6b-v3", false, true))
        assertThat(m.models[2]).isEqualTo(EdgeAsrModel("future", "future", true, false))

        routes.remove("/v1/pawn/edge/asr/models")
        assertThatThrownBy { client().asrModels() }
            .isInstanceOfSatisfying(EdgeException::class.java) { assertThat(it.unreachable).isTrue() }
    }

    @Test fun noServerIsUnreachable() {
        assertThatThrownBy { EdgeClient("", "").models() }
            .isInstanceOfSatisfying(EdgeException::class.java) { assertThat(it.unreachable).isTrue() }
        assertThatThrownBy { EdgeClient("http://127.0.0.1:1", "").models() }
            .isInstanceOfSatisfying(EdgeException::class.java) { assertThat(it.unreachable).isTrue() }
    }
}
