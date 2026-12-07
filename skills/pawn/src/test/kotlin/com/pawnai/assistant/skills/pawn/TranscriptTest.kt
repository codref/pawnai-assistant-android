package com.pawnai.assistant.skills.pawn

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import java.net.InetSocketAddress

/** `GET /v1/sessions/{id}/transcript` as pawn-server's sessions_api returns it. */
class TranscriptTest {
    private val body = """
        {"session_id": "weekly sync", "duration": 62.5,
         "files": [{"index": 0, "offset": 0.0, "duration": 30.0}, {"index": 1, "offset": 30.0, "duration": 32.5}],
         "speakers": [{"label": "SPEAKER_00", "name": "Davide", "speaker_id": "s1", "ignored": false},
                      {"label": "SPEAKER_01", "name": null, "speaker_id": null, "ignored": false}],
         "turns": [
           {"id": "a", "label": "SPEAKER_00", "start": 0.4, "end": 5.0,
            "segments": [{"id": "a", "start": 0.4, "end": 2.0, "text": " Ciao a tutti,"}, {"id": "b", "start": 2.1, "end": 5.0, "text": "iniziamo."}]},
           {"id": "c", "label": "SPEAKER_01", "start": 5.2, "end": 9.0, "segments": [{"id": "c", "start": 5.2, "end": 9.0, "text": "Ok."}]},
           {"id": "d", "label": "SPEAKER_01", "start": 9.5, "end": 9.6, "segments": [{"id": "d", "start": 9.5, "end": 9.6, "text": "  "}]}
         ],
         "captures": []}
    """.trimIndent()

    @Test fun turnsJoinTheirSegmentsAndCarrySpeakerNames() {
        val t = PawnServerClient.parseTranscript(Json.parseToJsonElement(body) as JsonObject, "x")
        assertThat(t.session).isEqualTo("weekly sync")
        assertThat(t.files).isEqualTo(2)
        assertThat(t.duration).isEqualTo(62.5)
        assertThat(t.turns).containsExactly(
            TranscriptTurn("SPEAKER_00", "Davide", 0.4, 5.0, "Ciao a tutti, iniziamo."),
            TranscriptTurn("SPEAKER_01", null, 5.2, 9.0, "Ok."),
        )
    }

    private var server: HttpServer? = null
    @After fun stop() { server?.stop(0) }

    @Test fun notTranscribedYetIsNullAndNamesArePathEncoded() {
        val paths = mutableListOf<String>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { server = it }
        srv.createContext("/") { ex ->
            paths += ex.requestURI.rawPath
            val (code, out) = when (ex.requestURI.rawPath) {
                "/v1/sessions/weekly%20sync/transcript" -> 200 to body
                "/v1/sessions/weekly%20sync" -> 200 to "{}"
                else -> 404 to """{"detail": "Unknown session"}"""
            }
            val bytes = out.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        srv.start()
        val c = PawnServerClient("http://127.0.0.1:${srv.address.port}", "t")
        assertThat(c.transcript("weekly sync")!!.turns).hasSize(2)
        assertThat(c.transcript("new-take")).isNull()
        assertThat(c.sessionExists("weekly sync")).isTrue()
        assertThat(c.sessionExists("new-take")).isFalse()
        assertThat(paths).contains("/v1/sessions/weekly%20sync/transcript", "/v1/sessions/new-take/transcript")
    }
}
