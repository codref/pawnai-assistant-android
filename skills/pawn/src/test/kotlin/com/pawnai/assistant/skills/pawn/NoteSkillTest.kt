package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

class NoteSkillTest {
    private lateinit var server: HttpServer
    private val drops = mutableListOf<Pair<String?, String>>()
    private var voiceTurns = 0
    @Volatile private var reply = """{"receipt":{"id":"d1","status":"new","duplicate":false},"speak":"Annotato."}"""
    @Volatile private var status = 201

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/assistants/drops") { ex ->
            drops += ex.requestHeaders.getFirst("Authorization") to ex.requestBody.readBytes().decodeToString()
            val bytes = reply.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/v1/pawn/voice") { ex -> voiceTurns++; ex.sendResponseHeaders(500, -1); ex.close() }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun settings(device: String = "") = object : PawnServerSettings {
        override val url = "http://127.0.0.1:${server.address.port}"
        override val token = "secret"
        override val deviceId = device
    }

    private fun ctx(s: PawnServerSettings? = settings(), lang: Lang = Lang.IT) =
        FakeSkillContext(lang = lang, services = if (s == null) Services() else Services.of(PawnServerSettings::class to s))

    private fun call(text: String, lang: Lang = Lang.IT) =
        Invocation("note", "note.drop", mapOf("text" to text), lang, "nota: $text", Invocation.Source.FAST_PATH)

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(NoteSkill()), Fixtures.resource("fixtures/note.fixtures"))

    @Test fun dropPostsTheTextAndSaysTheServerReply() = runTest {
        val r = NoteSkill().handle(call("chiama Anna"), ctx())
        assertThat((r.speech as Speech.Text).text).isEqualTo("Annotato: chiama Anna.")
        assertThat(r.floor).isEqualTo(Floor.Keep)
        assertThat(r.card).isEqualTo(Card.Message("Nota", "chiama Anna"))
        val (auth, body) = drops.single()
        assertThat(auth).isEqualTo("Bearer secret")
        assertThat(body).contains("\"text\":\"chiama Anna\"").contains("\"lang\":\"it\"").doesNotContain("device_id")
        assertThat(voiceTurns).isZero()
    }

    @Test fun dropSendsTheDeviceIdAndSaysAlreadyNoted() = runTest {
        reply = """{"receipt":{"id":"d1","status":"new","duplicate":true},"speak":"Already noted."}"""
        val r = NoteSkill().handle(call("buy milk", Lang.EN), ctx(settings("phone-1"), Lang.EN))
        assertThat((r.speech as Speech.Text).text).isEqualTo("Already noted: buy milk.")
        assertThat(drops.single().second).contains("\"device_id\":\"phone-1\"").contains("\"lang\":\"en\"")
    }

    @Test fun dropFailuresSayAShortLine() = runTest {
        status = 503; reply = """{"detail":"vault is not configured"}"""
        assertThat((NoteSkill().handle(call("x"), ctx()).speech as Speech.Text).text).isEqualTo("Non riesco a salvare la nota.")
        status = 401
        assertThat((NoteSkill().handle(call("x"), ctx()).speech as Speech.Text).text).isEqualTo("Il server ha rifiutato la nota.")
        val none = NoteSkill().handle(call("x"), ctx(s = null))
        assertThat((none.speech as Speech.Text).text).contains("non è configurato")
        assertThat(none.floor).isEqualTo(Floor.Keep)
    }

    @Test fun reminderSendsTheTimeAndSaysWhen() = runTest {
        reply = """{"receipt":{"id":"d2","duplicate":false,"remind_at":"2026-12-28T09:00:00+01:00"},"speak":"Ok, te lo ricordo domani alle 9:00."}"""
        val said = "ricordami di chiamare Anna domani alle 9"
        val r = NoteSkill().handle(Invocation("note", "note.remind", mapOf("text" to "Ricordami di chiamare"), Lang.IT, said, Invocation.Source.TOOL_CALL), ctx())
        assertThat((r.speech as Speech.Text).text).isEqualTo("Ok, te lo ricordo domani alle 9:00.")
        assertThat(drops.single().second).contains("\"text\":\"chiamare Anna\"").contains("\"when\":\"domani alle 9\"")
        reply = """{"receipt":{"id":"d2","duplicate":false},"speak":"Annotato."}"""
        val old = NoteSkill().handle(Invocation("note", "note.remind", mapOf("text" to "chiamare Anna"), Lang.IT, "x", Invocation.Source.TOOL_CALL), ctx())
        assertThat((old.speech as Speech.Text).text).contains("non ha impostato il promemoria")
        assertThat(drops.last().second).contains("\"when\":\"\"")
    }

    @Test fun parsesRemindersAndNotesLikeLinux() {
        fun r(s: String) = NoteParser.reminder(s)?.let { it.text to it.whenSaid }
        assertThat(r("ricordami tra qualche ora di chiamare Anna")).isEqualTo("chiamare Anna" to "tra qualche ora")
        assertThat(r("Ricordami di chiamare Anna domani alle 9.")).isEqualTo("chiamare Anna" to "domani alle 9")
        assertThat(r("remind me tomorrow at 9 to send the invoice")).isEqualTo("send the invoice" to "tomorrow at 9")
        assertThat(r("ricordami che lunedì prossimo scade il contratto")).isEqualTo("lunedì prossimo scade il contratto" to "lunedì prossimo")
        assertThat(r("ricordami di pagare la bolletta, grazie")).isEqualTo("pagare la bolletta" to null)
        assertThat(r("ricordami tra dieci minuti")).isNull()
        assertThat(r("ricordami perché siamo qui")).isNull()
        assertThat(r("ricordami il latte")).isNull()
        fun n(s: String) = NoteParser.drop(s)?.let { it.text to it.whenSaid }
        assertThat(n("nota: chiamare Anna domani")).isEqualTo("chiamare Anna domani" to "domani")
        assertThat(n("segnati alle 9 riunione")).isEqualTo("alle 9 riunione" to "alle 9")
        assertThat(n("annota domani piove")).isEqualTo("domani piove" to null)
        assertThat(n("segna questo punto come casa")).isNull()
        assertThat(n("note che cosa hai detto")).isNull()
        assertThat(NoteParser.readback("!task " + (1..14).joinToString(" "))).isEqualTo((1..12).joinToString(" ") + "…")
    }

    @Test fun parsesTheReceipt() {
        val o = Json.parseToJsonElement(
            """{"receipt":{"id":"d9","note_key":"k","status":"new","duplicate":true},"speak":"Già annotato."}""",
        ) as JsonObject
        assertThat(PawnServerClient.parseDrop(o)).isEqualTo(DropReceipt("Già annotato.", "d9", duplicate = true))
    }
}
