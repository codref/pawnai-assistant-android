package com.pawnai.assistant.skills.radio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class TuneInException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** A TuneIn search hit. */
data class Station(
    val guideId: String,
    val name: String,
    val subtext: String = "",
    val logo: String = "",
    val bitrate: Int = 0,
    val formats: String = "",
    val reliability: Int = 0,
    val nowPlaying: String = "",
)

/** `Describe.ashx` details. */
data class StationInfo(
    val guideId: String,
    val name: String = "",
    val slogan: String = "",
    val logo: String = "",
    val genre: String = "",
    val location: String = "",
    val language: String = "",
    val currentSong: String = "",
    val currentArtist: String = "",
)

/**
 * Minimal TuneIn (RadioTime OPML) client, JSON render. A port of the Linux assistant's `tunein.py`:
 * `Search.ashx` → stations, `Tune.ashx` → stream URLs, `Describe.ashx` → details. Geo-blocked or
 * unsupported stations tune to a `notcompatible` placeholder clip; those URLs are dropped so the caller
 * tries the next hit. Blocking: call it off the main thread.
 */
class TuneIn(private val fetch: (String) -> JsonElement = ::httpGetJson, private val cacheSize: Int = 32) {
    private val cache = object : LinkedHashMap<String, List<Station>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Station>>?) = size > cacheSize
    }

    private fun get(path: String, params: Map<String, String>): JsonElement {
        val query = (params + ("render" to "json")).entries.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }
        return try {
            fetch("$BASE/$path?$query")
        } catch (e: TuneInException) {
            throw e
        } catch (e: Exception) {
            throw TuneInException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    fun search(query: String): List<Station> {
        val key = query.trim().lowercase()
        synchronized(cache) { cache[key]?.let { return it } }
        val stations = parseSearch(get("Search.ashx", mapOf("query" to query, "types" to "station")))
        synchronized(cache) { cache[key] = stations }
        return stations
    }

    fun tune(guideId: String): List<String> = parseTune(get("Tune.ashx", mapOf("id" to guideId, "formats" to "mp3,aac,ogg,hls")))

    fun describe(guideId: String): StationInfo = parseDescribe(get("Describe.ashx", mapOf("id" to guideId)), guideId)

    companion object {
        const val BASE = "https://opml.radiotime.com"
        private const val TIMEOUT_MS = 4000

        fun httpGetJson(url: String): JsonElement {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.setRequestProperty("User-Agent", "pawn-assistant-android/0.1")
                conn.setRequestProperty("Accept", "application/json")
                if (conn.responseCode !in 200..299) throw TuneInException("HTTP ${conn.responseCode}")
                return Json.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() })
            } finally {
                conn.disconnect()
            }
        }

        fun https(url: String) = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url

        private fun body(data: JsonElement): List<JsonObject> {
            val o = data as? JsonObject ?: throw TuneInException("bad response")
            val head = o["head"] as? JsonObject
            val status = head?.str("status") ?: "200"
            if (status != "200") throw TuneInException(head?.str("fault") ?: "status $status")
            return (o["body"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        }

        /** Search results may nest outlines under `children`. */
        private fun flatten(items: List<JsonObject>): List<JsonObject> = items.flatMap { item ->
            listOf(item) + flatten((item["children"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>())
        }

        fun parseSearch(data: JsonElement): List<Station> = flatten(body(data)).mapNotNull { item ->
            if (item.str("item") != "station" || item.str("type") != "audio") return@mapNotNull null
            val gid = item.str("guide_id") ?: item.str("preset_id") ?: ""
            if (!gid.startsWith("s")) return@mapNotNull null
            Station(
                guideId = gid,
                name = item.str("text") ?: gid,
                subtext = item.str("subtext").orEmpty(),
                logo = https(item.str("image").orEmpty()),
                bitrate = item.int("bitrate"),
                formats = item.str("formats").orEmpty(),
                reliability = item.int("reliability"),
                nowPlaying = item.str("current_track").orEmpty(),
            )
        }

        fun isPlaceholder(url: String) = "notcompatible" in url || "/service/Audio/" in url

        /** Playable stream URLs, https first, placeholders dropped. */
        fun parseTune(data: JsonElement): List<String> = body(data)
            .mapNotNull { it.str("url")?.takeIf { u -> u.isNotEmpty() && !isPlaceholder(u) } }
            .distinct()
            .sortedBy { if (it.startsWith("https://")) 0 else 1 }

        fun parseDescribe(data: JsonElement, guideId: String): StationInfo {
            val item = body(data).firstOrNull { it.str("element") == "station" } ?: return StationInfo(guideId)
            return StationInfo(
                guideId = item.str("guide_id") ?: guideId,
                name = item.str("name").orEmpty(),
                slogan = item.str("slogan") ?: item.str("description").orEmpty(),
                logo = https(item.str("logo").orEmpty()),
                genre = item.str("genre_name").orEmpty(),
                location = item.str("location").orEmpty(),
                language = item.str("language").orEmpty(),
                currentSong = item.str("current_song").orEmpty(),
                currentArtist = item.str("current_artist").orEmpty(),
            )
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
        private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: 0
    }
}
