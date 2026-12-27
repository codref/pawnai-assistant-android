package com.pawnai.assistant.recording

import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.skills.pawn.SessionTranscript
import com.pawnai.assistant.skills.pawn.TranscriptTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the Console shows of a session's transcript. [files] = chunks the server has transcribed. */
data class TranscriptView(
    val session: String = "",
    val turns: List<TranscriptTurn> = emptyList(),
    val files: Int = 0,
    val duration: Double = 0.0,
    val loading: Boolean = false,
    val error: String? = null,
    /** Wall time of the last successful read; 0 = never. */
    val updatedAt: Long = 0,
)

/**
 * Reads a session's transcript back from pawn-server (`GET /v1/sessions/{label}/transcript`) while a live
 * take runs, so the conversation can be read as it goes. One view per session, shared by the Console card
 * and the full-screen transcript. Polling is driven by the UI ([follow] runs while it is on screen).
 */
class LiveTranscript(
    private val fetch: suspend (String) -> SessionTranscript?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(app: AppContainer) : this({ session ->
        val s = app.brain.server
        if (!s.configured) throw IllegalStateException("Pawn server not set up")
        withContext(Dispatchers.IO) { PawnServerClient(s.url, s.token, 20_000).transcript(session) }
    })

    private val views = mutableMapOf<String, MutableStateFlow<TranscriptView>>()

    fun view(session: String): StateFlow<TranscriptView> = flow(session).asStateFlow()

    private fun flow(session: String) = synchronized(views) { views.getOrPut(session) { MutableStateFlow(TranscriptView(session)) } }

    /** One read; errors land in the view (the previous turns stay). */
    suspend fun refresh(session: String): Boolean {
        val f = flow(session)
        f.update { it.copy(loading = true) }
        return try {
            val t = fetch(session)
            Log.i(TAG, "transcript $session: " + (t?.let { "${it.turns.size} turns, ${it.files} files, ${it.duration}s" } ?: "not on the server yet (404)"))
            f.update {
                if (t == null) it.copy(loading = false, error = null, updatedAt = now())
                else it.copy(turns = t.turns, files = t.files, duration = t.duration, loading = false, error = null, updatedAt = now())
            }
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.i(TAG, "transcript $session: ${e.message}")
            f.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            false
        }
    }

    /**
     * Poll [session] every [everyMs] (back off to [backoffMs] after an error), and at once whenever [nudge]
     * changes (a chunk was queued for transcription). Runs until cancelled.
     */
    suspend fun follow(session: String, nudge: Flow<Int>, everyMs: Long = 10_000, backoffMs: Long = 30_000) {
        var last = nudge.first()
        while (true) {
            val ok = refresh(session)
            val next = withTimeoutOrNull(if (ok) everyMs else backoffMs) { nudge.first { it != last } }
            if (next != null) {
                last = next
                // The worker needs a moment to pick the job up and write segments.
                delay(4_000)
            }
        }
    }

    companion object { private const val TAG = "PawnTranscript" }
}
