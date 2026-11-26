package com.pawnai.assistant.skills.pawn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Where pawn-server lives. Provided by the app (settings, Keystore-encrypted token). */
interface PawnServerSettings {
    val url: String
    val token: String
    val configured: Boolean get() = url.isNotBlank()
}

class PawnServerException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** [text] is to be spoken; [display] (markdown, optional) is detail for the screen only. */
data class VoiceAnswer(
    val text: String,
    val access: String = "chat",
    val controls: List<String> = emptyList(),
    val runId: String? = null,
    val display: String? = null,
)

/**
 * Client for pawn-server `POST /v1/pawn/voice` (Server-Sent Events: progress / answer / error / done),
 * the same protocol as the Linux assistant's plugin. Plain HttpURLConnection: runs on Android and in
 * JVM unit tests alike. Blocking; call from an IO dispatcher.
 */
class PawnServerClient(
    private val baseUrl: String,
    private val token: String = "",
    private val timeoutMs: Int = 90_000,
) {
    fun voice(conversation: String, message: String, access: String = "chat", lang: String = "it", onProgress: (String) -> Unit = {}): VoiceAnswer {
        val body = buildJsonObject {
            put("conversation", conversation); put("message", message); put("access", access); put("lang", lang)
        }.toString().toByteArray()
        val conn = try {
            (URL(baseUrl.trimEnd('/') + "/v1/pawn/voice").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = timeoutMs
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                setRequestProperty("User-Agent", "pawn-assistant-android/0.1")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
                outputStream.use { it.write(body) }
            }
        } catch (e: IOException) {
            throw PawnServerException("unreachable: ${e.message}", e)
        }
        try {
            val code = try { conn.responseCode } catch (e: IOException) { throw PawnServerException("unreachable: ${e.message}", e) }
            if (code !in 200..299) throw PawnServerException("HTTP $code")
            var answer: VoiceAnswer? = null
            conn.inputStream.bufferedReader().use { reader ->
                for ((event, data) in Sse.events(reader)) {
                    when (event) {
                        "progress" -> data.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let(onProgress)
                        "answer" -> answer = VoiceAnswer(
                            text = data.str("content").orEmpty(),
                            access = data.str("access") ?: access,
                            controls = (data["controls"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                            display = data.str("display")?.trim()?.takeIf { it.isNotEmpty() },
                        )
                        "error" -> throw PawnServerException(data.str("message") ?: "error")
                        "done" -> return (answer ?: throw PawnServerException("no answer")).copy(runId = data.str("run_id"))
                    }
                }
            }
            return answer ?: throw PawnServerException("no answer")
        } catch (e: PawnServerException) {
            throw e
        } catch (e: IOException) {
            throw PawnServerException("connection lost: ${e.message}", e)
        } finally {
            conn.disconnect()
        }
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}

/** Minimal SSE parser (comments skipped, multi-line data joined), as in the Linux client. */
object Sse {
    fun events(reader: BufferedReader): Sequence<Pair<String, JsonObject>> = sequence {
        var event = "message"
        val data = mutableListOf<String>()
        suspend fun SequenceScope<Pair<String, JsonObject>>.flush() {
            if (data.isNotEmpty()) yield(event to parse(data.joinToString("\n")))
            event = "message"; data.clear()
        }
        while (true) {
            val line = reader.readLine() ?: break
            when {
                line.isEmpty() -> flush()
                line.startsWith(":") -> {}
                else -> {
                    val field = line.substringBefore(':')
                    val value = line.substringAfter(':', "").removePrefix(" ")
                    if (field == "event") event = value else if (field == "data") data += value
                }
            }
        }
        flush()
    }

    private fun parse(s: String): JsonObject = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()
        ?: buildJsonObject { put("raw", s) }
}
