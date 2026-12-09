package com.pawnai.assistant.phonebridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** [code] is the HTTP status, or null when the server could not be reached at all. */
class PhoneBridgeException(message: String, val code: Int? = null, cause: Throwable? = null) : IOException(message, cause) {
    /** 401/403/404 on a device route: the server no longer knows this phone; register again. */
    val deviceGone: Boolean get() = code == 401 || code == 403 || code == 404
    /** Worth retrying later (network, 5xx, 429). */
    val transient: Boolean get() = code == null || code == 429 || code >= 500
}

/**
 * pawn-server `/v1/devices/` client. Registration uses the shared server token; every device route
 * uses the device's own token, so one phone can be revoked alone. Plain HttpURLConnection, blocking:
 * call from an IO dispatcher / worker thread. Same transport style as `PawnServerClient`.
 */
class PhoneBridgeClient(
    private val baseUrl: () -> String,
    private val timeoutMs: Int = 20_000,
) {
    constructor(baseUrl: String, timeoutMs: Int = 20_000) : this({ baseUrl }, timeoutMs)

    val configured: Boolean get() = baseUrl().isNotBlank()

    fun register(sharedToken: String, name: String): Registration {
        val o = call("POST", "/v1/devices/register", sharedToken, buildJsonObject {
            put("name", name); put("kind", "phone"); put("platform", "android")
        })
        val id = o.str("device_id") ?: throw PhoneBridgeException("register: no device_id")
        val token = o.str("device_token") ?: throw PhoneBridgeException("register: no device_token")
        return Registration(id, token)
    }

    /**
     * Tells the server which categories it may store (it purges the ones turned off). [capabilities]
     * (live tools this phone can run, e.g. "location_now") and [unifiedPushEndpoint] are left out when null.
     */
    fun update(
        deviceId: String,
        deviceToken: String,
        enabled: Collection<EventKind>,
        unifiedPushEndpoint: String? = null,
        capabilities: Collection<String>? = null,
    ) {
        val body = buildJsonObject {
            if (unifiedPushEndpoint != null) put("unifiedpush_endpoint", unifiedPushEndpoint)
            if (capabilities != null) put("capabilities", JsonArray(capabilities.map { JsonPrimitive(it) }))
            put("enabled_categories", JsonArray(enabled.map { JsonPrimitive(it.wire) }))
        }
        call("PUT", devicePath(deviceId), deviceToken, body)
    }

    fun sendEvents(deviceId: String, deviceToken: String, events: List<PhoneEvent>): IngestResult {
        if (events.isEmpty()) return IngestResult(0, 0)
        val o = call("POST", devicePath(deviceId) + "/events", deviceToken, buildJsonObject {
            put("events", JsonArray(events.map { it.toJson() }))
        })
        return IngestResult(o.int("accepted"), o.int("duplicates"), o.int("rejected"))
    }

    /** Unexpired commands waiting for this phone; the server marks them delivered. */
    fun pendingCommands(deviceId: String, deviceToken: String): List<DeviceCommand> {
        val o = call("GET", devicePath(deviceId) + "/commands/pending", deviceToken, null)
        return (o["commands"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(DeviceCommand::fromJson) }
    }

    /** Answers a command. False when the server already closed it (409: expired / answered). */
    fun postResult(deviceId: String, deviceToken: String, commandId: String, result: CommandResult): Boolean = try {
        call("POST", devicePath(deviceId) + "/commands/" + URLEncoder.encode(commandId, "UTF-8") + "/result", deviceToken, result.toJson())
        true
    } catch (e: PhoneBridgeException) {
        if (e.code == 409) false else throw e
    }

    /**
     * What the user is doing now, so pawn-server speaks where they are (`--device auto`).
     * [state] is active | idle | away. A 404 means an older server: callers just stop reporting.
     */
    fun presence(deviceId: String, deviceToken: String, presence: Presence) {
        call("POST", devicePath(deviceId) + "/presence", deviceToken, presence.toJson())
    }

    /** Upload one labelled wake clip (WAV) for shared wake-word training. */
    fun uploadWakeClip(deviceId: String, deviceToken: String, clip: WakeClip) {
        val fields = buildMap {
            put("label", clip.label); put("device_id", deviceId); put("score", "%.4f".format(java.util.Locale.ROOT, clip.score))
            put("ts", clip.capturedAtMs.toString())
        }
        multipart("/v1/assistants/wake/clips", deviceToken, fields, "clip.wav", clip.wav, "audio/wav")
    }

    /** The server's active wake model, or null when none is published. */
    fun currentWakeModel(deviceId: String, deviceToken: String): WakeModelInfo? {
        val o = call("GET", "/v1/assistants/wake/models/current?device_id=" + URLEncoder.encode(deviceId, "UTF-8"), deviceToken, null)
        val m = o["model"] as? JsonObject ?: return null
        return WakeModelInfo(
            version = m.str("version") ?: return null,
            name = m.str("name") ?: "hey_pawn",
            sha256 = m.str("sha256") ?: return null,
            wakeThreshold = ((m["thresholds"] as? JsonObject)?.get("wake") as? JsonPrimitive)?.contentOrNull?.toFloatOrNull(),
        )
    }

    fun downloadWakeModel(deviceId: String, deviceToken: String, version: String): ByteArray =
        raw("GET", "/v1/assistants/wake/models/" + URLEncoder.encode(version, "UTF-8") + "?device_id=" + URLEncoder.encode(deviceId, "UTF-8"), deviceToken)

    /**
     * What to play for [target] (`{shelf|latest|collection|query, kind?}`, pawnai docs/LIBRARY.md):
     * `{say, queue, pending, items, what}`. Queue URLs are server-relative: see [mediaUrl].
     */
    fun mediaResolve(deviceId: String, deviceToken: String, target: JsonObject, lang: String, narrate: Boolean = true): JsonObject =
        call("POST", devicePath(deviceId) + "/media/resolve", deviceToken, buildJsonObject {
            put("target", target); put("lang", lang); put("narrate", narrate)
        })

    /** Browse root (read-only): `{collections, shelves, resume}`. */
    fun mediaLibrary(deviceId: String, deviceToken: String): JsonObject =
        call("GET", devicePath(deviceId) + "/media/library", deviceToken, null)

    /** One page of playable items: a collection, a shelf (`listen` | `music`), a search, or all audio. */
    fun mediaItems(
        deviceId: String, deviceToken: String,
        collection: String = "", shelf: String = "", q: String = "", offset: Int = 0, limit: Int = 50,
    ): JsonObject {
        val query = listOf("collection" to collection, "shelf" to shelf, "q" to q)
            .filter { it.second.isNotBlank() }
            .map { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") } +
            listOf("offset=$offset", "limit=$limit")
        return call("GET", devicePath(deviceId) + "/media/items?" + query.joinToString("&"), deviceToken, null)
    }

    /** Where the user is in a library item; [state] is playing | paused | stopped | finished. */
    fun mediaProgress(deviceId: String, deviceToken: String, itemId: String, positionS: Double, state: String, seconds: Double? = null, title: String = "") {
        call("POST", devicePath(deviceId) + "/media/progress", deviceToken, buildJsonObject {
            put("item_id", itemId)
            put("position_s", positionS.coerceAtLeast(0.0))
            put("state", state)
            if (seconds != null && seconds > 0) put("seconds", seconds)
            if (title.isNotEmpty()) put("title", title.take(300))
        })
    }

    /** Server-relative `/v1/media/…` links → absolute on this server (signed: no auth header needed). */
    fun mediaUrl(url: String): String = if (url.startsWith("/")) baseUrl().trimEnd('/') + url else url

    /** Forget this phone: the server drops the device and every event it sent. */
    /**
     * Map data from this phone's trace and place events (pawnai `GET /v1/devices/{id}/places`).
     * [from] / [to] are ISO timestamps as a map block carries them; no [from] = the latest marks only.
     */
    fun places(deviceId: String, deviceToken: String, from: String?, to: String?): PlacesData {
        val query = listOf("from" to from, "to" to to)
            .mapNotNull { (k, v) -> v?.takeIf { it.isNotBlank() }?.let { k + "=" + URLEncoder.encode(it, "UTF-8") } } +
            "trace=${from != null}"
        return MapBlocks.places(call("GET", devicePath(deviceId) + "/places?" + query.joinToString("&"), deviceToken, null))
    }

    fun delete(deviceId: String, deviceToken: String) {
        call("DELETE", devicePath(deviceId), deviceToken, null)
    }

    private fun devicePath(id: String) = "/v1/devices/" + URLEncoder.encode(id, "UTF-8")

    private fun call(method: String, path: String, token: String, body: JsonObject?): JsonObject {
        val conn = try {
            (URL(baseUrl().trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 5000
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "pawn-assistant-android/0.1")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toString().toByteArray()) }
                }
            }
        } catch (e: IOException) {
            throw PhoneBridgeException("unreachable: ${e.message}", cause = e)
        }
        try {
            val code = try { conn.responseCode } catch (e: IOException) { throw PhoneBridgeException("unreachable: ${e.message}", cause = e) }
            if (code !in 200..299) {
                val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    ?.let { parse(it).str("detail") }
                throw PhoneBridgeException("HTTP $code" + (detail?.let { ": $it" } ?: ""), code)
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(text)
        } catch (e: PhoneBridgeException) {
            throw e
        } catch (e: IOException) {
            throw PhoneBridgeException("connection lost: ${e.message}", cause = e)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(method: String, path: String, token: String): HttpURLConnection = try {
        (URL(baseUrl().trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5000
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "pawn-assistant-android/0.1")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
    } catch (e: IOException) {
        throw PhoneBridgeException("unreachable: ${e.message}", cause = e)
    }

    private fun check(conn: HttpURLConnection) {
        val code = try { conn.responseCode } catch (e: IOException) { throw PhoneBridgeException("unreachable: ${e.message}", cause = e) }
        if (code !in 200..299) {
            val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()?.let { parse(it).str("detail") }
            throw PhoneBridgeException("HTTP $code" + (detail?.let { ": $it" } ?: ""), code)
        }
    }

    private fun raw(method: String, path: String, token: String): ByteArray {
        val conn = open(method, path, token)
        try {
            check(conn)
            return conn.inputStream.use { it.readBytes() }
        } catch (e: PhoneBridgeException) {
            throw e
        } catch (e: IOException) {
            throw PhoneBridgeException("connection lost: ${e.message}", cause = e)
        } finally {
            conn.disconnect()
        }
    }

    private fun multipart(path: String, token: String, fields: Map<String, String>, filename: String, payload: ByteArray, mime: String): JsonObject {
        val boundary = java.util.UUID.randomUUID().toString().replace("-", "")
        val body = java.io.ByteArrayOutputStream().apply {
            for ((k, v) in fields) write("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n".toByteArray())
            write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\nContent-Type: $mime\r\n\r\n".toByteArray())
            write(payload)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val conn = open("POST", path, token).apply {
            doOutput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            try { conn.outputStream.use { it.write(body) } } catch (e: IOException) { throw PhoneBridgeException("unreachable: ${e.message}", cause = e) }
            check(conn)
            return parse(conn.inputStream.bufferedReader().use { it.readText() })
        } catch (e: PhoneBridgeException) {
            throw e
        } catch (e: IOException) {
            throw PhoneBridgeException("connection lost: ${e.message}", cause = e)
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(s: String): JsonObject =
        runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
    private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0
}
