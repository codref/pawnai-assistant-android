package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Speech
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.LocalTime
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

class PhraserTest {
    @Test fun guardKeepsNumbersCalendarUnitsAndNegation() {
        val fact = "Timer di 5 minuti avviato."
        assertThat(PhraseGuard.firstOk("Fatto: 5 minuti, si parte.", fact, false)).isTrue()
        assertThat(PhraseGuard.firstOk("Fatto: 6 minuti, si parte.", fact, false)).isFalse()
        assertThat(PhraseGuard.firstOk("Fatto, 5 secondi.", fact, false)).isFalse()
        assertThat(PhraseGuard.firstOk("Oggi è lunedì 5.", "Oggi è martedì 5.", false)).isFalse()
        assertThat(PhraseGuard.firstOk("C'è un timer attivo.", "Nessun timer attivo.", false)).isFalse()
        assertThat(PhraseGuard.firstOk("Niente timer in corso.", "Nessun timer attivo.", false)).isTrue()
        assertThat(PhraseGuard.noNewFacts("Fra 1 minuto.", "Fra un minuto.")).isTrue()
        // Translated: weekday names change, numbers stay.
        assertThat(PhraseGuard.firstOk("Nous sommes mardi 5.", "Today is Tuesday 5.", true)).isTrue()
    }

    @Test fun cleanAndSplit() {
        assertThat(PhraseGuard.clean("REPLY: \"Fatto.\"")).isEqualTo("Fatto.")
        assertThat(PhraseGuard.clean("**Fatto**")).isNull()
        assertThat(PhraseGuard.clean("123")).isNull()
        assertThat(PhraseGuard.splitSentences("Uno. Due! Tre")).isEqualTo(listOf("Uno.", "Due!") to " Tre")
    }

    @Test fun promptTranslatesOtherLanguages() {
        val p = Phraser({ EdgeClient("", "") }, RemoteGate({ "" }), now = { LocalTime.of(20, 0) }, random = Random(1))
        val m = p.messages("clock.time", "quelle heure est-il", "It's 8 pm.", Lang.FR)
        assertThat(m[0].content).contains("Always reply in French").contains("translate it into French")
        assertThat(m[1].content).contains("NOW: evening").contains("REPLY IN: French")
    }

    private lateinit var server: HttpServer
    @Volatile private var sse = ""
    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/pawn/edge/phrase") { ex ->
            ex.requestBody.readBytes()
            val b = sse.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        server.start()
    }
    @After fun stop() = server.stop(0)

    private fun phraser(): Phraser {
        val url = "http://127.0.0.1:${server.address.port}"
        return Phraser({ EdgeClient(url, "") }, RemoteGate({ url }))
    }
    private fun deltas(vararg p: String) = p.joinToString("") { "event: delta\ndata: {\"text\": \"$it\"}\n\n" } + "event: done\ndata: {}\n\n"

    // Real time: the first-sentence deadline must not be skipped by a virtual clock.
    @Test fun streamsGuardedSentencesOrFallsBack(): Unit = runBlocking {
        val backgroundScope = CoroutineScope(Dispatchers.IO)
        sse = deltas("Pronti, ", "5 minuti e via. ", "Buona pasta! ", "Terza frase.")
        val ok = phraser().phrase("timer.set", "timer 5 minuti", "Timer di 5 minuti avviato.", Lang.IT, backgroundScope)
        assertThat((ok as Speech.Stream).sentences.toList()).containsExactly("Pronti, 5 minuti e via.", "Buona pasta!")

        sse = deltas("Pronti, 7 minuti. ")
        val bad = phraser().phrase("timer.set", "timer 5 minuti", "Timer di 5 minuti avviato.", Lang.IT, backgroundScope)
        assertThat(bad).isEqualTo(Speech.Text("Timer di 5 minuti avviato."))

        sse = "event: error\ndata: {\"message\": \"model is not loaded\"}\n\n"
        val p = phraser()
        assertThat(p.phrase("timer.set", "", "Fatto.", Lang.IT, backgroundScope)).isEqualTo(Speech.Text("Fatto."))
        assertThat(p.available()).contains("not loaded")
    }
}
