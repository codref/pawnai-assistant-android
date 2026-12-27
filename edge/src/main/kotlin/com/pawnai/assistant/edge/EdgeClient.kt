package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.HttpFailure
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.Sse
import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.num
import com.pawnai.assistant.sdk.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * A failed edge call. [unreachable]: the server (or this endpoint, on an older server: 404/405/501)
 * is not there, so every role should skip it for a while; otherwise only the failing role should.
 */
class EdgeException(message: String, val unreachable: Boolean = false, val status: Int? = null, cause: Throwable? = null) :
    IOException(message, cause)

data class EdgeTimeouts(
    val connectMs: Int = 1_500,
    val intentMs: Int = 4_000,
    val phraseFirstTokenMs: Int = 2_500,
    val asrMs: Int = 6_000,
    val jsonMs: Int = 5_000,
)

data class EdgeModel(val id: String, val provider: String?)
/** `GET /v1/pawn/models`: [default] for conversations, [background] for chores (ambient checks). */
data class EdgeModels(val default: String?, val background: String?, val models: List<EdgeModel>)
/** `POST /v1/pawn/edge/intent`: [content] is the model's JSON object, as text. */
/**
 * One `model` choice for `/v1/pawn/edge/asr`, from `GET /v1/pawn/edge/asr/models`. [label] is the
 * engine's real id (e.g. `nvidia/parakeet-tdt-0.6b-v3`); [serverEngine] marks the server-wide
 * transcription engine rather than a small edge Whisper.
 */
data class EdgeAsrModel(val id: String, val label: String, val detectsLanguage: Boolean, val serverEngine: Boolean)

data class EdgeAsrModels(val default: String?, val models: List<EdgeAsrModel>)

data class EdgeIntent(val content: String, val model: String?, val ms: Double?)
data class EdgeAsr(val text: String, val ms: Double?, val model: String?, val language: String?, val languageProb: Double?)
data class ChatMessage(val role: String, val content: String)

/**
 * pawn-server's edge endpoints: small models the assistant borrows for intent parsing, reply
 * phrasing and speech recognition (pawnai docs/EDGE_PROTOCOL.md). Blocking calls; run them on an IO
 * dispatcher. Port of the Linux assistant's `backends/edge_client.py`.
 */
class EdgeClient(
    private val baseUrl: String,
    private val token: String,
    val timeouts: EdgeTimeouts = EdgeTimeouts(),
) {
    val configured get() = baseUrl.isNotBlank()

    /** Round trip to `GET /health` in ms. */
    fun health(): Long {
        val t0 = System.nanoTime()
        mapped { http.open("GET", "/health").close() }
        return (System.nanoTime() - t0) / 1_000_000
    }

    fun models(): EdgeModels {
        val o = json("GET", "/v1/pawn/models", null, timeouts.jsonMs)
        val list = (o["models"] as? JsonArray)?.mapNotNull { e ->
            (e as? JsonObject)?.str("id")?.let { EdgeModel(it, e.str("provider")) }
        }.orEmpty()
        return EdgeModels(o.str("default"), o.str("background"), list)
    }

    /**
     * What `/v1/pawn/edge/asr` accepts as `model`. An older server answers 404, which throws an
     * [EdgeException] with `unreachable = true`: callers fall back to their own list.
     */
    fun asrModels(): EdgeAsrModels {
        val path = "/v1/pawn/edge/asr/models"
        val o = json("GET", path, null, timeouts.jsonMs)
        val list = (o["models"] as? JsonArray)?.mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val id = m.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            EdgeAsrModel(
                id = id,
                label = m.str("label") ?: id,
                detectsLanguage = m.bool("detects_language") ?: true,
                serverEngine = m.bool("server_engine") ?: false,
            )
        }.orEmpty()
        return EdgeAsrModels(o.str("default"), list)
    }

    /** Ask the server to load [parts] ("llm", "tts", "asr") now; returns the parts it accepted. */
    fun warm(parts: List<String>, models: List<String> = emptyList(), asrModel: String? = null): List<String> {
        val body = buildJsonObject {
            put("parts", buildJsonArray { parts.forEach { add(JsonPrimitive(it)) } })
            val m = models.filter { it.isNotBlank() }.distinct()
            if (m.isNotEmpty()) put("models", buildJsonArray { m.forEach { add(JsonPrimitive(it)) } })
            if (!asrModel.isNullOrBlank()) put("asr_model", asrModel)
        }
        val o = json("POST", "/v1/pawn/edge/warm", body, timeouts.jsonMs)
        return (o["parts"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
    }

    /** One structured completion constrained by [schema]. An empty answer is an error (fall back, don't guess). */
    fun intent(system: String, text: String, schema: JsonObject, model: String? = null): EdgeIntent {
        val body = buildJsonObject {
            put("system", system)
            put("text", text.trim().take(MAX_INTENT_TEXT))
            put("schema", schema)
            if (!model.isNullOrBlank()) put("model", model)
        }
        val o = json("POST", "/v1/pawn/edge/intent", body, timeouts.intentMs)
        val content = when (val c = o["content"]) {
            is JsonObject -> c.toString()
            is JsonPrimitive -> c.contentOrNull.orEmpty()
            else -> ""
        }.trim()
        if (content.isEmpty() || content == "{}") throw EdgeException("empty intent from ${o.str("model") ?: "the server"}")
        return EdgeIntent(content, o.str("model"), o.num("ms"))
    }

    /**
     * Streamed chat completion: text pieces as they arrive. Fails (before any piece) on an `error`
     * event, a missing first token within [EdgeTimeouts.phraseFirstTokenMs], or a stream with no text.
     */
    fun phrase(
        messages: List<ChatMessage>,
        temperature: Double? = null,
        topP: Double? = null,
        maxTokens: Int? = null,
        stop: List<String> = emptyList(),
        model: String? = null,
        repeatPenalty: Double? = null,
    ): Flow<String> = flow {
        val body = buildJsonObject {
            put("messages", buildJsonArray {
                messages.forEach { m -> add(buildJsonObject { put("role", m.role); put("content", m.content) }) }
            })
            temperature?.let { put("temperature", it) }
            topP?.let { put("top_p", it) }
            maxTokens?.let { put("max_tokens", it) }
            repeatPenalty?.let { put("repeat_penalty", it) }
            if (stop.isNotEmpty()) put("stop", buildJsonArray { stop.forEach { add(JsonPrimitive(it)) } })
            if (!model.isNullOrBlank()) put("model", model)
        }
        mapped { http.open("POST", "/v1/pawn/edge/phrase", token, body, timeouts.phraseFirstTokenMs, accept = "text/event-stream") }.use { r ->
            try {
                readPhrase(r.reader) { emit(it) }
            } catch (e: SocketTimeoutException) {
                throw EdgeException("timeout: ${e.message}", cause = e)
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Transcribe a 16 kHz mono WAV. Without [language], the server picks one of [languages] and reports it. */
    fun asr(
        wav: ByteArray,
        language: String? = null,
        prompt: String? = null,
        model: String? = null,
        languages: List<String> = emptyList(),
        prompts: Map<String, String> = emptyMap(),
    ): EdgeAsr {
        val fields = buildMap {
            if (!language.isNullOrBlank()) put("language", language)
            if (!prompt.isNullOrBlank()) put("prompt", prompt)
            if (!model.isNullOrBlank()) put("model", model)
            if (languages.isNotEmpty()) put("languages", languages.joinToString(","))
            if (prompts.isNotEmpty()) put("prompts", JsonObject(prompts.mapValues { JsonPrimitive(it.value) }).toString())
        }
        val o = mapped { http.upload("/v1/pawn/edge/asr", token, fields, "utt.wav", wav, "audio/wav", timeouts.asrMs) }
        return EdgeAsr(
            text = o.str("text").orEmpty().trim(),
            ms = o.num("ms"),
            model = o.str("model"),
            language = o.str("language")?.takeIf { it.isNotBlank() },
            languageProb = o.num("language_prob"),
        )
    }

    // -- plumbing -----------------------------------------------------------------------------

    private val http = PawnHttp(baseUrl, connectMs = timeouts.connectMs, readMs = timeouts.jsonMs)

    private fun json(method: String, path: String, body: JsonObject?, readMs: Int): JsonObject =
        mapped { http.json(method, path, token, body, readMs) }

    private inline fun <T> mapped(block: () -> T): T = try {
        block()
    } catch (e: HttpFailure) {
        throw when (e.kind) {
            HttpFailure.Kind.STATUS -> EdgeException("HTTP ${e.code}: ${e.detail ?: "no detail"}", unreachable = e.code in OLD_SERVER, status = e.code, cause = e)
            HttpFailure.Kind.UNREACHABLE -> EdgeException(e.message.orEmpty(), unreachable = true, cause = e)
            else -> EdgeException(e.message.orEmpty(), cause = e)
        }
    }

    companion object {
        /** The server cuts there too. */
        const val MAX_INTENT_TEXT = 500
        /** An older pawn-server without the edge endpoints: treat as unreachable. */
        private val OLD_SERVER = setOf(404, 405, 501)

        /**
         * Read a `/edge/phrase` stream: each `delta` text to [onPiece]; `done` ends it; an `error`
         * event, or no text at all, throws. Shared with the contract tests.
         */
        suspend fun readPhrase(reader: BufferedReader, onPiece: suspend (String) -> Unit) {
            var any = false
            var model: String? = null
            for ((event, data) in Sse.events(reader)) {
                when (event) {
                    "delta" -> data.str("text")?.takeIf { it.isNotEmpty() }?.let { any = true; onPiece(it) }
                    "error" -> throw EdgeException(data.str("message") ?: "phrase failed")
                    "done" -> { model = data.str("model"); break }
                }
            }
            if (!any) throw EdgeException("${model ?: "the model"} returned no text")
        }
    }
}
