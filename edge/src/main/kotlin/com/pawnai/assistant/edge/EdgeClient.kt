package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.Sse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID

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
        send("GET", "/health", null, timeouts.jsonMs, auth = false).use { }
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
        request("POST", "/v1/pawn/edge/phrase", body, timeouts.phraseFirstTokenMs, accept = "text/event-stream").use { r ->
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
        val boundary = "pawn-" + UUID.randomUUID().toString().replace("-", "")
        val out = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        if (!language.isNullOrBlank()) field("language", language)
        if (!prompt.isNullOrBlank()) field("prompt", prompt)
        if (!model.isNullOrBlank()) field("model", model)
        if (languages.isNotEmpty()) field("languages", languages.joinToString(","))
        if (prompts.isNotEmpty()) field("prompts", JsonObject(prompts.mapValues { JsonPrimitive(it.value) }).toString())
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"utt.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        out.write(wav)
        out.write("\r\n--$boundary--\r\n".toByteArray())
        val o = send("POST", "/v1/pawn/edge/asr", out.toByteArray(), timeouts.asrMs, contentType = "multipart/form-data; boundary=$boundary")
            .use { parseObject(it.reader.readText(), "/v1/pawn/edge/asr") }
        return EdgeAsr(
            text = o.str("text").orEmpty().trim(),
            ms = o.num("ms"),
            model = o.str("model"),
            language = o.str("language")?.takeIf { it.isNotBlank() },
            languageProb = o.num("language_prob"),
        )
    }

    // -- plumbing -----------------------------------------------------------------------------

    private class Response(val conn: HttpURLConnection, val reader: BufferedReader) : AutoCloseable {
        override fun close() { runCatching { reader.close() }; conn.disconnect() }
    }

    private fun json(method: String, path: String, body: JsonObject?, readMs: Int): JsonObject =
        request(method, path, body, readMs).use { parseObject(it.reader.readText(), path) }

    private fun request(method: String, path: String, body: JsonObject?, readMs: Int, auth: Boolean = true, accept: String = "application/json") =
        send(method, path, body?.toString()?.toByteArray(), readMs, auth, accept, if (body != null) "application/json" else null)

    private fun send(
        method: String, path: String, body: ByteArray?, readMs: Int,
        auth: Boolean = true, accept: String = "application/json", contentType: String? = null,
    ): Response {
        if (!configured) throw EdgeException("no server configured", unreachable = true)
        val conn = try {
            (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeouts.connectMs
                readTimeout = readMs
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", USER_AGENT)
                if (auth && token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    doOutput = true
                    contentType?.let { setRequestProperty("Content-Type", it) }
                    outputStream.use { it.write(body) }
                }
            }
        } catch (e: SocketTimeoutException) {
            throw EdgeException("timeout: ${e.message}", cause = e)
        } catch (e: IOException) {
            throw EdgeException("unreachable: ${e.message}", unreachable = true, cause = e)
        }
        val code = try {
            conn.responseCode
        } catch (e: SocketTimeoutException) {
            conn.disconnect(); throw EdgeException("timeout: ${e.message}", cause = e)
        } catch (e: IOException) {
            conn.disconnect(); throw EdgeException("unreachable: ${e.message}", unreachable = true, cause = e)
        }
        if (code !in 200..299) {
            val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
            conn.disconnect()
            throw EdgeException("HTTP $code: ${errorDetail(detail)}", unreachable = code in OLD_SERVER, status = code)
        }
        return Response(conn, conn.inputStream.bufferedReader())
    }

    companion object {
        const val USER_AGENT = "pawn-assistant-android/0.1"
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

        /** The `detail` of an error body: its `message` (or the text) when it is a JSON object. */
        fun errorDetail(body: String?): String {
            if (body.isNullOrBlank()) return "no detail"
            val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return body.take(200)
            return when (val d = o["detail"]) {
                is JsonObject -> d.str("message") ?: d.toString()
                is JsonPrimitive -> d.contentOrNull ?: body
                else -> o.str("message") ?: body.take(200)
            }
        }

        private fun parseObject(text: String, path: String): JsonObject =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: throw EdgeException("bad JSON from $path")

        internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
        internal fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    }
}
