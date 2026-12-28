package com.pawnai.assistant.recording

import android.net.ConnectivityManager
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.MicCapture
import com.pawnai.assistant.edge.EdgeClient
import com.pawnai.assistant.edge.EdgeTimeouts
import com.pawnai.assistant.phonebridge.Wav
import com.pawnai.assistant.recorder.InsightCard
import com.pawnai.assistant.recorder.InsightsAnswer
import com.pawnai.assistant.recorder.InsightsAsk
import com.pawnai.assistant.recorder.InsightsEngine
import com.pawnai.assistant.recorder.InsightsException
import com.pawnai.assistant.recorder.InsightsView
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.skills.pawn.PawnServerException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Live insights for the takes of [RecorderHost]: the [InsightsEngine] over pawn-server's speech
 * recognition and `/v1/pawn/live/insights`. A pinned card is saved as a note of the recording.
 */
class InsightsHost(private val app: AppContainer) {
    private val engine = InsightsEngine(app.scope, ::transcribe, ::ask)
    val view: StateFlow<InsightsView> = engine.view
    /** The planner event of the running or next take. */
    @Volatile private var eventId = ""

    fun event(id: String) { eventId = id; engine.event(id) }

    /** A take starts. */
    fun begin() {
        if (app.recorderSettings.insights.value.on && app.server.configured) engine.start(eventId) else engine.drop()
    }

    /** Recorder frames, after the gain. */
    fun feed(frame: ShortArray) = engine.feed(frame, MicCapture.RATE)

    fun end() { eventId = ""; engine.finish() }
    fun drop() = engine.drop()
    fun pause(on: Boolean) = engine.pause(on)
    fun dismiss(id: String) = engine.dismiss(id)

    /** Keep a card: it becomes a note of the take, so it reaches the session. */
    suspend fun pin(card: InsightCard) {
        val it = app.language.prior().canonical == Lang.IT
        val label = when (card.kind) {
            "question" -> if (it) "Domanda" else "Question"
            "commitment" -> if (it) "Impegno" else "Commitment"
            else -> if (it) "Punto fermo" else "Agreed"
        }
        app.recorder.note("$label: ${card.text}")
        engine.pin(card.id)
    }

    private fun network() {
        if (!app.recorderSettings.insights.value.wifiOnly) return
        if (app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) throw InsightsException("waiting for Wi-Fi")
    }

    /** Its own request, past the gate of the voice turns: a slow answer here must not send those to the phone's models. */
    private suspend fun transcribe(pcm: ShortArray, rate: Int): String = withContext(Dispatchers.IO) {
        network()
        if (pcm.maxOf { abs(it.toInt()) } < SILENT_PEAK) return@withContext ""
        val language = app.language.state.value
        val locked = language.mode != LanguageControl.AUTO
        EdgeClient(app.server.url, app.server.token, EdgeTimeouts(asrMs = 30_000)).asr(
            Wav.pcm16(pcm, rate), language = language.current.code.takeIf { locked },
            model = app.brainSettings.current.asrModel.ifBlank { null },
            languages = if (locked) emptyList() else language.allowed.map { it.code },
        ).text
    }

    private suspend fun ask(a: InsightsAsk): InsightsAnswer = withContext(Dispatchers.IO) {
        network()
        try {
            val got = PawnServerClient(app.server.url, app.server.token, 45_000).insights(a.text, a.summary, a.shown, a.eventId, app.language.prior().code)
            InsightsAnswer(got.summary, got.topics, got.cards.map { InsightCard("", it.kind, it.text, it.why, it.quote) })
        } catch (e: PawnServerException) {
            throw InsightsException(e.message.orEmpty(), e.code)
        }
    }

    private companion object { const val SILENT_PEAK = 330 }
}
