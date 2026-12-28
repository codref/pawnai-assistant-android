package com.pawnai.assistant.recorder

import java.util.UUID
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One thing worth a glance during a take. [kind]: question | commitment | affirmation. */
data class InsightCard(
    val id: String, val kind: String, val text: String, val why: String = "",
    /** The words it came from. */
    val quote: String = "",
    /** Seconds into the take. */
    val atSec: Int = 0,
    /** Kept as a note of the recording. */
    val pinned: Boolean = false,
)

data class InsightsAsk(val text: String, val summary: String = "", val shown: List<String> = emptyList(), val eventId: String = "")
data class InsightsAnswer(val summary: String = "", val topics: List<String> = emptyList(), val cards: List<InsightCard> = emptyList())

/** The server did not answer. [code]: the HTTP status, null when it was not reached. */
class InsightsException(message: String, val code: Int? = null) : Exception(message)

data class InsightsView(
    val state: State = State.IDLE,
    val topics: List<String> = emptyList(),
    val cards: List<InsightCard> = emptyList(),
    val summary: String = "",
    val error: String = "",
) {
    enum class State { IDLE, STARTING, LISTENING, OFFLINE, UNSUPPORTED, PAUSED, FINISHING, RECAP }

    val blank: Boolean get() = topics.isEmpty() && cards.isEmpty() && summary.isBlank()
}

/**
 * Live insights for one take at a time: audio in, topics and cards out (the Linux assistant's `insights`).
 *
 * [feed] runs on the recorder's thread and only collects samples. A coroutine turns 20–30 s pieces into
 * text and asks pawn-server about once a minute, one request at a time. When it cannot keep up it drops
 * the oldest audio: the recording itself is never affected.
 */
class InsightsEngine(
    private val scope: CoroutineScope,
    private val transcribe: suspend (ShortArray, Int) -> String,
    private val ask: suspend (InsightsAsk) -> InsightsAnswer,
    private val clock: () -> Long = System::currentTimeMillis,
    private val intervalMs: Long = 60_000,
    private val maxPerMinute: Int = 1,
) {
    private class Piece(val pcm: ShortArray, val rate: Int)

    private inner class Take(var eventId: String, var paused: Boolean) {
        val started = clock()
        val pieces = ArrayDeque<Piece>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        var state = InsightsView.State.STARTING
        var error = ""
        var summary = ""
        /** Said since the last answer. */
        var text = ""
        /** Current first; [allTopics] is every one, for the recap. */
        var topics = listOf<String>()
        var allTopics = listOf<String>()
        var cards = listOf<InsightCard>()
        /** Over the rate limit for now. */
        var waiting = listOf<InsightCard>()
        var shownAt = listOf<Long>()
        /** Everything ever proposed: never again. */
        val texts = mutableListOf<String>()
        var asked = started
        // The open piece.
        var blocks = mutableListOf<ShortArray>()
        var count = 0
        var rate = 0
        val live get() = take === this
        val over get() = state == InsightsView.State.FINISHING || state == InsightsView.State.RECAP
    }

    private val lock = Any()
    @Volatile private var take: Take? = null
    private val _view = MutableStateFlow(InsightsView())
    val view: StateFlow<InsightsView> = _view.asStateFlow()

    fun start(eventId: String = "", paused: Boolean = false) {
        val t = synchronized(lock) { Take(eventId, paused).also { take = it; publish(it) } }
        scope.launch {
            try {
                if (connect(t)) follow(t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RecorderLog.e("insights stopped", e)
                change(t) { state = InsightsView.State.OFFLINE; error = "stopped after an error" }
            }
        }
    }

    /** The take ended: use what is left, then show the recap. */
    fun finish() = synchronized(lock) {
        val t = take ?: return@synchronized
        if (t.over || t.state == InsightsView.State.UNSUPPORTED) return@synchronized
        cut(t, TAIL_MIN_S)
        t.state = InsightsView.State.FINISHING
        t.wake.trySend(Unit)
        publish(t)
    }

    /** Forget the take. */
    fun drop() = synchronized(lock) {
        val t = take
        take = null
        _view.value = InsightsView()
        t?.wake?.trySend(Unit)
        Unit
    }

    fun pause(on: Boolean) = synchronized(lock) {
        val t = take ?: return@synchronized
        if (t.over) return@synchronized
        t.paused = on
        if (on) { t.blocks = mutableListOf(); t.count = 0 }
        publish(t)
    }

    /** The running take belongs to this planner event. */
    fun event(id: String) = synchronized(lock) { take?.eventId = id }

    /** Microphone samples, in order; never blocks on the network. */
    fun feed(samples: ShortArray, rate: Int) = synchronized(lock) {
        val t = take ?: return@synchronized
        if (t.paused || t.over || t.state == InsightsView.State.UNSUPPORTED || samples.isEmpty()) return@synchronized
        if (t.rate != 0 && t.rate != rate) cut(t, TAIL_MIN_S)
        t.rate = rate
        t.blocks += samples.copyOf()
        t.count += samples.size
        val seconds = t.count.toDouble() / rate
        if (seconds >= PIECE_MIN_S && (seconds >= PIECE_MAX_S || rms(samples) < QUIET_RMS)) cut(t)
    }

    private fun cut(t: Take, minimum: Double = 0.0) {
        val blocks = t.blocks
        val count = t.count
        t.blocks = mutableListOf(); t.count = 0
        if (count == 0 || count < minimum * t.rate) return
        while (t.pieces.size >= BACKLOG) {
            t.pieces.removeFirst()
            RecorderLog.i("insights: skipped a piece, transcription is behind")
        }
        val pcm = ShortArray(count)
        var at = 0
        for (b in blocks) { b.copyInto(pcm, at); at += b.size }
        t.pieces.addLast(Piece(pcm, t.rate))
        t.wake.trySend(Unit)
    }

    /** Is the endpoint there? An empty request is refused (422) without a model call. */
    private suspend fun connect(t: Take): Boolean {
        while (t.live && t.state != InsightsView.State.FINISHING) {
            try {
                ask(InsightsAsk(""))
                break
            } catch (e: InsightsException) {
                if (e.code == 422) break
                if (e.code in MISSING) {
                    RecorderLog.i("insights not available on this server: ${e.message}")
                    change(t) { state = InsightsView.State.UNSUPPORTED; error = e.message.orEmpty(); pieces.clear(); blocks.clear() }
                    return false
                }
                change(t) { if (!over) state = InsightsView.State.OFFLINE; error = e.message.orEmpty() }
                val until = clock() + RETRY_MS
                while (t.live && t.state != InsightsView.State.FINISHING && clock() < until) delay(250)
            }
        }
        if (!t.live) return false
        change(t) { if (!over) { state = InsightsView.State.LISTENING; error = "" } }
        return true
    }

    private suspend fun follow(t: Take) {
        while (t.live) {
            val piece = synchronized(lock) { t.pieces.removeFirstOrNull() }
            if (piece != null) hear(t, piece) else withTimeoutOrNull(1_000) { t.wake.receive() }
            if (!t.live) return
            val ended = synchronized(lock) { t.state == InsightsView.State.FINISHING && t.pieces.isEmpty() }
            val words = t.text.split(' ').count { it.isNotBlank() }
            val due = clock() - t.asked >= intervalMs && words >= MIN_WORDS && !t.paused && synchronized(lock) { t.pieces.isEmpty() }
            if (due || (ended && words >= LAST_MIN_WORDS)) think(t)
            release(t, everything = ended)
            if (ended) { change(t) { state = InsightsView.State.RECAP }; return }
        }
    }

    private suspend fun hear(t: Take, piece: Piece) {
        val said = try {
            transcribe(piece.pcm, piece.rate).trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // a lost piece only means fewer cards
            RecorderLog.w("insights: transcription failed: ${e.message}")
            trouble(t, e.message ?: "no transcription")
            return
        }
        change(t) {
            if (state == InsightsView.State.OFFLINE) { state = InsightsView.State.LISTENING; error = "" }
            if (said.isNotEmpty()) text = "$text $said".trim().takeLast(MAX_PENDING_CHARS)
        }
    }

    private suspend fun think(t: Take) {
        t.asked = clock()
        val text = t.text
        val out = try {
            ask(InsightsAsk(text, t.summary, t.texts.takeLast(20), t.eventId))
        } catch (e: InsightsException) { // the text stays for the next round
            RecorderLog.w("insights: ${e.message}")
            trouble(t, e.message.orEmpty())
            return
        }
        change(t) {
            this.text = this.text.drop(text.length).trim()
            if (out.summary.isNotBlank()) summary = out.summary
            if (out.topics.isNotEmpty()) topics = out.topics
            val known = allTopics.map { it.lowercase() }.toSet()
            allTopics = (allTopics + out.topics.filter { it.lowercase() !in known }).take(MAX_TOPICS)
            val at = ((clock() - started) / 1000).toInt()
            val new = out.cards.filter { it.text.isNotBlank() }.map { it.copy(id = UUID.randomUUID().toString().take(8), atSec = at, pinned = false) }
            texts += new.map { it.text }
            waiting = waiting + new
            error = ""
            if (state == InsightsView.State.OFFLINE) state = InsightsView.State.LISTENING
        }
    }

    private fun trouble(t: Take, message: String) = change(t) {
        error = message
        if (state == InsightsView.State.LISTENING) state = InsightsView.State.OFFLINE
    }

    /** Waiting cards go on screen, at most [maxPerMinute] a minute; all of them when the take is over. */
    private fun release(t: Take, everything: Boolean) {
        val now = clock()
        synchronized(lock) {
            t.shownAt = t.shownAt.filter { now - it < 60_000 }
            val ready = t.waiting.take(if (everything) t.waiting.size else (maxPerMinute - t.shownAt.size).coerceAtLeast(0))
            if (ready.isEmpty()) return
            t.waiting = t.waiting.drop(ready.size)
            t.cards = t.cards + ready
            t.shownAt = t.shownAt + List(ready.size) { now }
            publish(t)
        }
    }

    /** Marks the card as kept; the host saves it as a note. Null when it is gone or already kept. */
    fun pin(id: String): InsightCard? = synchronized(lock) {
        val t = take ?: return@synchronized null
        val card = t.cards.firstOrNull { it.id == id && !it.pinned } ?: return@synchronized null
        t.cards = t.cards.map { if (it.id == id) it.copy(pinned = true) else it }
        publish(t)
        card
    }

    fun dismiss(id: String) = synchronized(lock) {
        val t = take ?: return@synchronized
        t.cards = t.cards.filter { it.id != id }
        publish(t)
    }

    private inline fun change(t: Take, f: Take.() -> Unit) = synchronized(lock) { t.f(); publish(t) }

    /** Under [lock]. */
    private fun publish(t: Take) {
        if (!t.live) return
        val state = if (t.paused && !t.over && t.state != InsightsView.State.UNSUPPORTED) InsightsView.State.PAUSED else t.state
        _view.value = InsightsView(state, if (t.state == InsightsView.State.RECAP) t.allTopics else t.topics, t.cards, t.summary, t.error)
    }

    private fun rms(s: ShortArray): Double {
        var sum = 0.0
        for (v in s) sum += v.toDouble() * v
        return sqrt(sum / s.size)
    }

    private companion object {
        /** Cut at the first quiet moment after this… */
        const val PIECE_MIN_S = 20.0
        /** …and here at the latest. */
        const val PIECE_MAX_S = 30.0
        const val TAIL_MIN_S = 2.0
        /** int16, about −44 dBFS. */
        const val QUIET_RMS = 200.0
        /** Pieces waiting for a slow server; older ones are dropped. */
        const val BACKLOG = 6
        const val MIN_WORDS = 25
        const val LAST_MIN_WORDS = 8
        const val MAX_PENDING_CHARS = 12_000
        const val RETRY_MS = 30_000L
        const val MAX_TOPICS = 12
        val MISSING = setOf(401, 403, 404, 405, 501)
    }
}
