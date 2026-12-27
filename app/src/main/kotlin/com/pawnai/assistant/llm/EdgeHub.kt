package com.pawnai.assistant.llm

import android.util.Log
import com.pawnai.assistant.edge.EdgeAsr
import com.pawnai.assistant.edge.EdgeAsrModels
import com.pawnai.assistant.edge.EdgeClient
import com.pawnai.assistant.edge.EdgeException
import com.pawnai.assistant.edge.EdgeModels
import com.pawnai.assistant.edge.EdgeRole
import com.pawnai.assistant.edge.Phraser
import com.pawnai.assistant.edge.RemoteGate
import com.pawnai.assistant.edge.RemoteToolSelector
import com.pawnai.assistant.phonebridge.Wav
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.settings.ServerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * pawn-server's edge models for this app: one [RemoteGate] shared by intent parsing, phrasing and
 * speech recognition, so an unreachable server is skipped by all of them at once.
 */
class EdgeHub(private val server: ServerSettings, private val brain: BrainSettings) {
    val gate = RemoteGate({ server.url })
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun client() = EdgeClient(server.url, server.token)

    val selector = RemoteToolSelector(::client, gate) { brain.current.intentModel.ifBlank { null } }
    val phraser = Phraser(::client, gate, model = { brain.current.phraseModel.ifBlank { null } })

    /** Ask the server to load what this session will use remotely; fire and forget. */
    fun warm() {
        val c = brain.current
        val parts = buildList {
            if (BackendId.REMOTE in c.chain && gate.unavailable(EdgeRole.LLM) == null) add("llm")
            else if (c.phrase && gate.unavailable(EdgeRole.PHRASE) == null) add("llm")
            if (c.remoteAsr && gate.unavailable(EdgeRole.ASR) == null) add("asr")
        }
        if (parts.isEmpty()) return
        scope.launch {
            try {
                client().warm(parts, listOf(c.intentModel, c.phraseModel), c.asrModel.ifBlank { null })
            } catch (e: EdgeException) {
                Log.i("PawnEdge", "warm failed: ${e.message}")
                if (e.unreachable) gate.failed(EdgeRole.LLM, e)
            }
        }
    }

    /** Remote speech recognition comes first for this turn (switched on and not tripped). */
    fun asrFirst(): Boolean = brain.current.remoteAsr && gate.unavailable(EdgeRole.ASR) == null

    /**
     * Transcribe one utterance (16 kHz mono PCM) on the server. [forced] pins the language; else the
     * server picks one of [candidates] and reports it. Null on failure (the gate is tripped).
     */
    suspend fun transcribe(pcm: ShortArray, forced: Lang?, candidates: List<Lang>): EdgeAsr? =
        withContext(Dispatchers.IO) {
            try {
                client().asr(
                    Wav.pcm16(pcm),
                    language = forced?.code,
                    model = brain.current.asrModel.ifBlank { null },
                    languages = if (forced == null) candidates.map { it.code } else emptyList(),
                ).also { gate.ok(EdgeRole.ASR) }
            } catch (e: EdgeException) {
                Log.w("PawnEdge", "remote asr failed: ${e.message}")
                gate.failed(EdgeRole.ASR, e)
                null
            }
        }

    /** The server's model catalog (Brain screen pickers). Blocking. */
    fun models(): EdgeModels = client().models()

    /** The server's speech-recognition choices (Brain screen picker). Blocking. */
    fun asrModels(): EdgeAsrModels = client().asrModels()
}
