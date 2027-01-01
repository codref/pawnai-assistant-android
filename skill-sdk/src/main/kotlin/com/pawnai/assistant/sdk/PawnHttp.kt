package com.pawnai.assistant.sdk

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** Why a request gave no answer. [detail] is the server's own `detail` text, when it sent one. */
class HttpFailure(
    val kind: Kind,
    message: String,
    val code: Int? = null,
    val detail: String? = null,
    cause: Throwable? = null,
) : IOException(message, cause) {
    enum class Kind { UNREACHABLE, TIMEOUT, STATUS, LOST }
}

/** One open answer. Close it (or `use` it) to free the connection. */
class HttpAnswer internal constructor(private val conn: HttpURLConnection) : AutoCloseable {
    val body: InputStream by lazy { conn.inputStream }
    val reader: BufferedReader by lazy { body.bufferedReader() }

    /** Drop the connection from another thread: a blocked read on [reader] then fails at once. */
    fun abort() = conn.disconnect()

    override fun close() {
        runCatching { body.close() }
        conn.disconnect()
    }
}

/**
 * The one HTTP client for pawn-server: JSON, uploads, bytes and event streams, with one kind of
 * error ([HttpFailure]). Plain HttpURLConnection, blocking: call it from an IO dispatcher.
 */
class PawnHttp(
    private val baseUrl: () -> String,
    private val connectMs: Int = 5_000,
    private val readMs: Int = 15_000,
) {
    constructor(baseUrl: String, connectMs: Int = 5_000, readMs: Int = 15_000) : this({ baseUrl }, connectMs, readMs)

    /** Last touch on each connection before it opens: certificate pinning, for one. */
    var prepare: (HttpURLConnection) -> Unit = {}

    val configured: Boolean get() = baseUrl().isNotBlank()

    /** Server-relative links → absolute on this server. */
    fun absolute(url: String): String = if (url.startsWith("/")) baseUrl().trimEnd('/') + url else url

    fun json(method: String, path: String, token: String = "", body: JsonObject? = null, readMs: Int = this.readMs): JsonObject =
        guarded { open(method, path, token, body, readMs).use { parse(it.reader.readText()) } }

    fun bytes(method: String, path: String, token: String = "", readMs: Int = this.readMs): ByteArray =
        guarded { open(method, path, token, readMs = readMs, accept = "*/*").use { it.body.readBytes() } }

    /** A form upload with one file part named `file`. */
    fun upload(
        path: String, token: String, fields: Map<String, String>, filename: String, payload: ByteArray, mime: String, readMs: Int = this.readMs,
    ): JsonObject {
        val boundary = "pawn-" + UUID.randomUUID().toString().replace("-", "")
        val out = ByteArrayOutputStream(payload.size + 1024)
        for ((k, v) in fields) out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n".toByteArray())
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\nContent-Type: $mime\r\n\r\n".toByteArray())
        out.write(payload)
        out.write("\r\n--$boundary--\r\n".toByteArray())
        return guarded {
            send("POST", path, token, out.toByteArray(), "multipart/form-data; boundary=$boundary", "application/json", readMs)
                .use { parse(it.reader.readText()) }
        }
    }

    /** An answer to read piece by piece (server-sent events). A failure while reading is a plain IOException. */
    fun open(
        method: String, path: String, token: String = "", body: JsonObject? = null,
        readMs: Int = this.readMs, accept: String = "application/json",
    ): HttpAnswer = send(method, path, token, body?.toString()?.toByteArray(), body?.let { "application/json" }, accept, readMs)

    private fun send(
        method: String, path: String, token: String, body: ByteArray?, contentType: String?, accept: String, readMs: Int,
    ): HttpAnswer {
        if (!configured) throw HttpFailure(HttpFailure.Kind.UNREACHABLE, "no server configured")
        var conn: HttpURLConnection? = null
        val code = try {
            conn = (URL(absolute(path)).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectMs
                readTimeout = readMs
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", USER_AGENT)
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
                prepare(this)
                if (body != null) {
                    doOutput = true
                    contentType?.let { setRequestProperty("Content-Type", it) }
                    outputStream.use { it.write(body) }
                }
            }
            conn.responseCode
        } catch (e: SocketTimeoutException) {
            conn?.disconnect()
            throw HttpFailure(HttpFailure.Kind.TIMEOUT, "timeout: ${e.message}", cause = e)
        } catch (e: IOException) {
            conn?.disconnect()
            throw HttpFailure(HttpFailure.Kind.UNREACHABLE, "unreachable: ${e.message}", cause = e)
        }
        if (code !in 200..299) {
            val text = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
            conn.disconnect()
            throw HttpFailure(HttpFailure.Kind.STATUS, "HTTP $code", code, errorDetail(text))
        }
        return HttpAnswer(conn)
    }

    /** Reading the answer can fail too: same exception type, so callers handle one. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: HttpFailure) {
        throw e
    } catch (e: SocketTimeoutException) {
        throw HttpFailure(HttpFailure.Kind.TIMEOUT, "timeout: ${e.message}", cause = e)
    } catch (e: IOException) {
        throw HttpFailure(HttpFailure.Kind.LOST, "connection lost: ${e.message}", cause = e)
    }

    companion object {
        const val USER_AGENT = "pawn-assistant-android/0.1"

        /** One path or query piece, percent-encoded. */
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        /** `?a=1&b=2` from the pairs that have a value; empty when none has. */
        fun query(vararg pairs: Pair<String, Any?>): String = pairs
            .filter { (_, v) -> v != null && v.toString().isNotBlank() }
            .joinToString("&") { (k, v) -> k + "=" + enc(v.toString()) }
            .let { if (it.isEmpty()) "" else "?$it" }

        fun parse(text: String): JsonObject =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

        /** The `detail` of an error body: its `message` (or the text) when it is a JSON object. */
        fun errorDetail(body: String?): String? {
            if (body.isNullOrBlank()) return null
            val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return body.take(200)
            return when (val d = o["detail"]) {
                is JsonObject -> d.str("message") ?: d.toString()
                is JsonPrimitive -> d.contentOrNull ?: body
                else -> o.str("message") ?: body.take(200)
            }
        }
    }
}

// Reading JSON objects by key: missing, null or of another type = null.
fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.list(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
