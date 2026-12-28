package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.skills.pawn.Listening
import com.pawnai.assistant.skills.pawn.PawnServerSettings
import com.pawnai.assistant.skills.pawn.PawnSkill
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.FakeTimerService
import com.pawnai.assistant.testkit.Fixtures
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Long speech is content, never a command: the scenarios of the Linux assistant's test_long_speech.py. */
class LongSpeechTest {
    private lateinit var server: HttpServer
    private val sent = mutableListOf<String>()
    @Volatile private var up = true

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/pawn/voice") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            if (up) sent += Json.parseToJsonElement(body).jsonObject.getValue("message").jsonPrimitive.content
            val bytes = "event: answer\ndata: {\"content\":\"Capito.\",\"controls\":[]}\n\nevent: done\ndata: {}\n\n".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(if (up) 200 else 500, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private val timers = FakeTimerService()
    private val ctx by lazy {
        val settings = object : PawnServerSettings {
            override val url = "http://127.0.0.1:${server.address.port}"
            override val token = "t"
        }
        FakeSkillContext(services = Services.of(PawnServerSettings::class to settings, TimerService::class to timers))
    }
    private val skills = RouterTest().allSkills()
    private val pawn = skills.filterIsInstance<PawnSkill>().single()
    private var asked = 0
    /** Would turn anything it is shown into a timer. */
    private val eager = SelectorBackend("local", ToolSelector { u, l, _ ->
        asked++
        Selection.Call(Invocation("timer", "timer.set", mapOf("duration" to 300), l, u, Invocation.Source.TOOL_CALL))
    }, quick = true)
    private val router = Router(SkillRegistry(skills), listOf(eager, SkillBackend("pawn", "pawn"))).apply { remoteSkills = setOf("pawn") }

    private suspend fun say(text: String) = router.handle(text, ctx)
    private val Turn.said get() = (result.speech as? Speech.Text)?.text

    @Test fun `a monologue that opens a conversation reaches pawn whole`() = runTest {
        val text = "Facciamo una conversazione, vorrei capire che cosa fare in caso di incidenti di cyber security, quali sono i passi da seguire"
        val t = say(text)
        assertThat(t.invocation?.intentId).isEqualTo("pawn.start")
        assertThat(t.rule).isEqualTo("opener+content")
        assertThat(t.said).isEqualTo("Capito.") // pawn's answer, not "Dimmi."
        assertThat(sent).containsExactly(text)
        assertThat(router.floorHolder).isEqualTo("pawn")
        assertThat(asked).isEqualTo(0)
    }

    @Test fun `a long sentence about a timer is not a timer`() = runTest {
        val text = "ho messo un timer di cinque minuti ma poi il server si è fermato e non so se è partito"
        val t = say(text)
        assertThat(t.rule).isEqualTo("long-content")
        assertThat(sent).containsExactly(text)
        assertThat(timers.started).isEmpty()
        assertThat(asked).isEqualTo(0)
    }

    @Test fun `ascoltami inside a long sentence is not listen mode`() = runTest {
        say("volevo fare una conversazione, ascoltami un pochettino, quindi stiamo parlando di sicurezza informatica e vorrei capire meglio")
        assertThat(pawn.listening).isEqualTo(Listening.OFF)
        assertThat(sent).hasSize(1)
    }

    @Test fun `long speech mid-conversation never ends it or runs a command`() = runTest {
        say("parliamo")
        listOf(
            "quando ho finito la riunione di oggi ti racconto cosa è successo con il cliente",
            "ho chiuso la conversazione con mio fratello e poi ho messo un timer per la pasta",
            "poi ti racconto una cosa che però riguarda il timer che avevo messo stamattina presto",
        ).forEach { text ->
            assertThat(say(text).rule).isEqualTo("long-content")
            assertThat(router.floorHolder).isEqualTo("pawn")
        }
        assertThat(sent).hasSize(3)
        assertThat(say("fine conversazione").invocation?.intentId).isEqualTo("pawn.end")
        assertThat(router.floorHolder).isNull()
    }

    @Test fun `short commands and long dictation stay what they are`() = runTest {
        assertThat(say("metti un timer di cinque minuti").rule).isEqualTo("short-command")
        val note = say("nota: comprare il latte, chiamare il dentista e ricordarsi di pagare la bolletta della luce")
        assertThat(note.invocation?.intentId).isEqualTo("note.drop")
        assertThat(note.rule).isEqualTo("dictated")
    }

    @Test fun `a story is taken in, asked about and sent whole`() = runTest {
        val first = "Ti racconto una cosa, ieri sono andato in ufficio e il server era di nuovo spento."
        val open = say(first)
        assertThat(open.rule).isEqualTo("opener+content")
        assertThat(open.said).isEqualTo("Ti ascolto.")
        val more = say("E ho finito.") // sounds like the end of the chat; here it is the end of the story… but not alone
        assertThat(more.rule).isEqualTo("telling")
        assertThat(more.said).isNull()
        assertThat(router.floorListenMs).isEqualTo(PawnSkill.LISTEN_PAUSE_MS)
        assertThat(sent).isEmpty()

        assertThat(router.silence(ctx)?.said).isEqualTo("È tutto?")
        assertThat(router.floorListenMs).isEqualTo(PawnSkill.LISTEN_ANSWER_MS)
        val answer = say("sì e dimmi cosa ne pensi di tutta questa storia del server e del backup")
        assertThat(answer.said).isEqualTo("Capito.")
        assertThat(sent.single()).startsWith("$first E ho finito. e dimmi cosa ne pensi")
        assertThat(pawn.listening).isEqualTo(Listening.OFF)
        assertThat(router.silence(ctx)).isNull() // nothing more to ask
    }

    @Test fun `no answer to the question sends the story`() = runTest {
        say("ti racconto una cosa")
        say("il server era spento")
        router.silence(ctx)
        val t = router.silence(ctx)!!
        assertThat(t.said).isEqualTo("Capito.")
        assertThat(t.rule).isEqualTo("silence")
        assertThat(sent).containsExactly("il server era spento")
    }

    @Test fun `going on, saying no, asking the time, and dropping it`() = runTest {
        say("ti racconto una cosa")
        say("prima parte")
        router.silence(ctx)
        assertThat(say("che ore sono").skillId).isEqualTo("clock") // a command still is one while the question is open
        assertThat(pawn.listening).isEqualTo(Listening.ASKING)
        assertThat(say("e poi è successo anche che il collega ha riavviato tutto senza dire niente").said).isNull()
        assertThat(pawn.listening).isEqualTo(Listening.TAKING_IN)
        router.silence(ctx)
        assertThat(say("no").said).isEqualTo("Ok, continua.")
        assertThat(say("lascia perdere").said).isEqualTo("Ok, lascio perdere.")
        assertThat(pawn.holdsStory).isFalse()
        assertThat(sent).isEmpty()
        assertThat(router.floorHolder).isEqualTo("pawn")
    }

    @Test fun `ti racconto and then nothing lets the floor go`() = runTest {
        say("ti racconto una cosa")
        assertThat(router.silence(ctx)).isNull()
        assertThat(pawn.listening).isEqualTo(Listening.OFF)
    }

    @Test fun `an unanswered story says so`() = runTest {
        up = false
        say("ti racconto una cosa")
        say("il server era spento")
        assertThat(say("è tutto").said).contains("Non riesco a raggiungere pawn")
        val long = say("e allora volevo chiederti se secondo te conviene cambiare il disco oppure aspettare ancora un mese")
        assertThat(long.said).isNotEmpty()
        assertThat(long.result.floor).isNotEqualTo(Floor.Keep)
        assertThat(timers.started).isEmpty()
    }

    @Test fun `a long utterance drops an open question`() = runTest {
        val r = Router(SkillRegistry(skills), listOf(SelectorBackend("local", { _, l, reg ->
            val intent = reg.skill("timer")!!.intents.first { it.id == "timer.set" }
            Selection.Incomplete(Invocation("timer", "timer.set", emptyMap(), l, "", Invocation.Source.TOOL_CALL), intent.slots.first { it.required }, "missing")
        }, quick = true), SkillBackend("pawn", "pawn")))
        assertThat(r.handle("mettimi un bel timer dai", ctx).route).isEqualTo(Route.ASK)
        assertThat(r.handle("in realtà volevo chiederti un'altra cosa sul server che si è fermato stanotte per cinque minuti", ctx).rule).isEqualTo("long-content")
        assertThat(r.handle("cinque minuti", ctx).route).isNotEqualTo(Route.ANSWER)
    }

    /** Every skill's own phrases, buried in a long sentence, are content; at its start only openers and dictation run. */
    @Test fun `no phrase runs from inside a long sentence`() = runTest {
        val it = RouterTest().fixtureFiles.flatMap { f -> Fixtures.resource("fixtures/$f.fixtures") }.filter { f -> f.lang == Lang.IT && f.intent != null }
        assertThat(it.size).isGreaterThan(100)
        val r = Router(SkillRegistry(skills), listOf(SelectorBackend("words", { _, _, _ -> Selection.Reply("Ah.") })))
        val grabbed = it.flatMap { f ->
            r.floorTimedOut(); pawn.release()
            val inside = r.handle("ieri sera mentre parlavo con mio fratello ${f.utterance} e poi abbiamo cambiato discorso insieme agli altri", ctx)
            r.floorTimedOut(); pawn.release()
            val start = r.handle("${f.utterance} e poi volevo dirti anche che ieri sera con mio fratello abbiamo cambiato discorso", ctx)
            listOfNotNull(
                "inside: ${f.utterance} → ${inside.rule} ${inside.invocation?.intentId}".takeIf { inside.rule != "long-content" },
                "start: ${f.utterance} → ${start.rule}".takeIf { start.rule !in setOf("long-content", "opener+content", "dictated") },
            )
        }
        assertThat(grabbed).isEmpty()
    }
}
