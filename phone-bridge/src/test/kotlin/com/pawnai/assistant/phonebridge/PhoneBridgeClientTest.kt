package com.pawnai.assistant.phonebridge

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

class PhoneBridgeClientTest {
    private data class Req(val method: String, val path: String, val auth: String?, val body: String, val query: String? = null)

    private lateinit var server: HttpServer
    private val requests = mutableListOf<Req>()
    @Volatile private var status = 200
    @Volatile private var reply = "{}"

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += Req(ex.requestMethod, ex.requestURI.path, ex.requestHeaders.getFirst("Authorization"), ex.requestBody.readBytes().decodeToString(), ex.requestURI.rawQuery)
            val bytes = reply.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private val client get() = PhoneBridgeClient("http://127.0.0.1:${server.address.port}/")
    private fun body(i: Int = requests.lastIndex) = Json.parseToJsonElement(requests[i].body).jsonObject

    @Test fun registerUsesTheSharedTokenAndReturnsTheDeviceToken() {
        reply = """{"device_id":"abc","device_token":"dev-tok","name":"Pixel"}"""
        val r = client.register("shared", "Pixel")
        assertThat(r).isEqualTo(Registration("abc", "dev-tok"))
        assertThat(requests.single().method).isEqualTo("POST")
        assertThat(requests.single().path).isEqualTo("/v1/devices/register")
        assertThat(requests.single().auth).isEqualTo("Bearer shared")
        assertThat(body()["name"]!!.jsonPrimitive.content).isEqualTo("Pixel")
    }

    @Test fun updateSendsCategoriesAndOptionalEndpointWithTheDeviceToken() {
        client.update("abc", "dev-tok", listOf(EventKind.SMS, EventKind.LOCATION))
        assertThat(requests.last().method).isEqualTo("PUT")
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc")
        assertThat(requests.last().auth).isEqualTo("Bearer dev-tok")
        assertThat(body()["enabled_categories"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("sms", "location")
        assertThat(body()).doesNotContainKey("unifiedpush_endpoint")
        assertThat(body()).doesNotContainKey("capabilities")

        client.update("abc", "dev-tok", emptyList(), unifiedPushEndpoint = "https://ntfy/x")
        assertThat(body()["unifiedpush_endpoint"]!!.jsonPrimitive.content).isEqualTo("https://ntfy/x")
        assertThat(body()["enabled_categories"]).isEqualTo(JsonArray(emptyList()))

        client.update("abc", "dev-tok", listOf(EventKind.STATUS), capabilities = listOf("location_now", "status_now"))
        assertThat(body()["capabilities"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("location_now", "status_now")
    }

    @Test fun sendEventsPostsTheBatchAndParsesCounts() {
        reply = """{"accepted":1,"duplicates":1,"rejected":0}"""
        val events = listOf(
            PhoneEvent(EventKind.SMS, 1_700_000_000_000, "sms:42", buildJsonObject { put("address", "+39 333"); put("body", "ciao") }),
            PhoneEvent(EventKind.STATUS, 1_700_000_000_500, "status:1", text = "battery 80%"),
        )
        val r = client.sendEvents("abc", "dev-tok", events)
        assertThat(r).isEqualTo(IngestResult(1, 1, 0))
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc/events")
        assertThat(requests.last().auth).isEqualTo("Bearer dev-tok")
        val sent = body()["events"]!!.jsonArray.map { it.jsonObject }
        assertThat(sent).hasSize(2)
        assertThat(sent[0]["kind"]!!.jsonPrimitive.content).isEqualTo("sms")
        assertThat(sent[0]["ts"]!!.jsonPrimitive.long).isEqualTo(1_700_000_000_000)
        assertThat(sent[0]["dedup_key"]!!.jsonPrimitive.content).isEqualTo("sms:42")
        assertThat(sent[0]["payload"]!!.jsonObject["body"]!!.jsonPrimitive.content).isEqualTo("ciao")
        assertThat(sent[0]).doesNotContainKey("text")
        assertThat(sent[1]["text"]!!.jsonPrimitive.content).isEqualTo("battery 80%")
    }

    @Test fun emptyBatchMakesNoRequest() {
        assertThat(client.sendEvents("abc", "t", emptyList())).isEqualTo(IngestResult(0, 0))
        assertThat(requests).isEmpty()
    }

    @Test fun deleteUsesTheDeviceToken() {
        reply = """{"deleted":"abc","events_removed":3}"""
        client.delete("abc", "dev-tok")
        assertThat(requests.single().method).isEqualTo("DELETE")
        assertThat(requests.single().path).isEqualTo("/v1/devices/abc")
        assertThat(requests.single().auth).isEqualTo("Bearer dev-tok")
    }

    @Test fun httpErrorsCarryCodeAndDetail() {
        status = 401; reply = """{"detail":"Invalid or missing device token"}"""
        assertThatThrownBy { client.delete("abc", "bad") }
            .isInstanceOfSatisfying(PhoneBridgeException::class.java) { e ->
                assertThat(e.code).isEqualTo(401)
                assertThat(e.deviceGone).isTrue()
                assertThat(e.transient).isFalse()
                assertThat(e.message).contains("Invalid or missing device token")
            }
        status = 503; reply = ""
        assertThatThrownBy { client.sendEvents("abc", "t", listOf(PhoneEvent(EventKind.CALL, 1, "c"))) }
            .isInstanceOfSatisfying(PhoneBridgeException::class.java) { assertThat(it.transient).isTrue() }
    }

    @Test fun pendingCommandsAreParsed() {
        reply = """{"commands":[
            {"id":"c1","tool":"sms_send","args":{"to":"+39 333","body":"ciao"},"action":true,"expires_at":"2025-11-24T16:00:00"},
            {"id":"bad"}
        ]}"""
        val cmds = client.pendingCommands("abc", "dev-tok")
        assertThat(requests.last().method).isEqualTo("GET")
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc/commands/pending")
        assertThat(requests.last().auth).isEqualTo("Bearer dev-tok")
        assertThat(cmds).hasSize(1)
        assertThat(cmds[0].tool).isEqualTo("sms_send")
        assertThat(cmds[0].action).isTrue()
        assertThat(cmds[0].arg("body")).isEqualTo("ciao")
        assertThat(cmds[0].expiresAtMs).isEqualTo(1_764_000_000_000)
    }

    @Test fun resultIsPostedAnd409MeansAlreadyClosed() {
        assertThat(client.postResult("abc", "dev-tok", "c1", CommandResult.denied())).isTrue()
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc/commands/c1/result")
        assertThat(body()["status"]!!.jsonPrimitive.content).isEqualTo("denied")
        assertThat(body()).doesNotContainKey("result")

        status = 409; reply = """{"detail":"command is expired"}"""
        assertThat(client.postResult("abc", "dev-tok", "c1", CommandResult.ok(buildJsonObject { put("lat", 45.1) }))).isFalse()
        assertThat(body()["result"]!!.jsonObject["lat"]!!.jsonPrimitive.content).isEqualTo("45.1")
    }

    @Test fun unreachableServerIsTransient() {
        val dead = PhoneBridgeClient("http://127.0.0.1:1")
        assertThatThrownBy { dead.register("s", "p") }
            .isInstanceOfSatisfying(PhoneBridgeException::class.java) { assertThat(it.code).isNull(); assertThat(it.transient).isTrue() }
    }

    @Test fun mediaResolveAndProgressUseTheDeviceToken() {
        reply = """{"say":"Riproduco.","queue":[{"item_id":"a1","title":"So What","url":"/v1/media/a1?sig=x"}]}"""
        val o = client.mediaResolve("abc", "dev-tok", buildJsonObject { put("shelf", "music") }, "it")
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc/media/resolve")
        assertThat(requests.last().auth).isEqualTo("Bearer dev-tok")
        assertThat(body()["target"]!!.jsonObject["shelf"]!!.jsonPrimitive.content).isEqualTo("music")
        assertThat(body()["narrate"]!!.jsonPrimitive.content).isEqualTo("true")
        assertThat(o["say"]!!.jsonPrimitive.content).isEqualTo("Riproduco.")

        reply = "{}"
        client.mediaProgress("abc", "dev-tok", "a1", -2.0, "paused", seconds = 562.0, title = "So What")
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc/media/progress")
        assertThat(body()["position_s"]!!.jsonPrimitive.content).isEqualTo("0.0")
        assertThat(body()["state"]!!.jsonPrimitive.content).isEqualTo("paused")

        assertThat(client.mediaUrl("/v1/media/a1?sig=x")).isEqualTo("http://127.0.0.1:${server.address.port}/v1/media/a1?sig=x")
        assertThat(client.mediaUrl("https://cdn/x.mp3")).isEqualTo("https://cdn/x.mp3")
    }

    @Test fun placesSendsTheRangeAndParsesTheMap() {
        reply = """{"tiles":{"url":"https://t/{z}/{x}/{y}.png"},"marks":[{"lat":45.0,"lon":7.0,"label":"Parking","kind":"parking"}],
            "path":[[[45.0,7.0,1],[45.1,7.1,2]],[]],"totals":{"distance_m":1500,"steps":2100}}"""
        val d = client.places("abc", "dev-tok", "2026-12-08T08:00:00Z", null)
        assertThat(requests.last().path).isEqualTo("/v1/devices/abc/places")
        assertThat(requests.last().query).isEqualTo("from=2026-12-08T08%3A00%3A00Z&trace=true")
        assertThat(requests.last().auth).isEqualTo("Bearer dev-tok")
        assertThat(d.path).containsExactly(listOf(45.0 to 7.0, 45.1 to 7.1))
        assertThat(d.marks.single().kind).isEqualTo("parking")
        assertThat(d.tileUrl).isEqualTo("https://t/{z}/{x}/{y}.png")
        assertThat(d.distanceM).isEqualTo(1500)
        assertThat(d.steps).isEqualTo(2100)

        client.places("abc", "dev-tok", null, null)
        assertThat(requests.last().query).isEqualTo("trace=false")
    }
}
