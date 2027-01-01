package com.pawnai.reader.core

import com.pawnai.assistant.sdk.HttpAnswer
import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.sdk.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

data class Paired(val deviceId: String, val token: String)
data class Voice(val id: String, val label: String)

/** Pawn's reader routes (pawnai: pawn_server/core/reader_api.py). The token opens these and nothing else. */
open class ReaderApi(private val http: PawnHttp, private val paired: Paired) {
    private val base = "/v1/devices/${PawnHttp.enc(paired.deviceId)}/reader"

    private fun get(path: String) = http.json("GET", base + path, paired.token)
    private fun post(path: String, body: JsonObject = JsonObject(emptyMap()), readMs: Int = 60_000) = http.json("POST", base + path, paired.token, body, readMs)
    private fun ids(ids: List<String>) = JsonObject(mapOf("ids" to JsonArray(ids.map(::JsonPrimitive))))
    private fun one(id: String) = "/items/${PawnHttp.enc(id)}"

    open fun manifest(): JsonObject = get("/manifest")
    open fun items(ids: List<String>): List<JsonObject> = post("/items", ids(ids)).list("items")
    open fun annotations(ids: List<String>): List<JsonObject> = post("/annotations", ids(ids)).list("annotations")
    open fun changes(ops: List<JsonObject>): List<JsonObject> = post("/changes", JsonObject(mapOf("changes" to JsonArray(ops)))).list("results")
    open fun article(id: String): JsonObject = get(one(id))
    open fun image(id: String, src: String, width: Int, gray: Boolean): HttpAnswer =
        http.open("GET", base + one(id) + "/image" + PawnHttp.query("src" to src, "width" to width, "gray" to gray), paired.token, readMs = 60_000, accept = "image/jpeg")
    open fun audio(id: String): HttpAnswer = http.open("GET", base + one(id) + "/audio", paired.token, readMs = 60_000, accept = "audio/*")
    open fun narrate(id: String, lang: String, voice: String) {
        post(one(id) + "/narrate", JsonObject(mapOf("lang" to JsonPrimitive(lang), "voice" to JsonPrimitive(voice))))
    }
    /** Part → hash of the text Pawn holds. */
    open fun bookParts(id: String): Map<Int, String> =
        get("/books/${PawnHttp.enc(id)}/parts").obj("parts").orEmpty().entries.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v.jsonPrimitive.content } }.toMap()
    open fun putBookPart(id: String, part: Int, markdown: String, pageStarts: List<Int>) {
        val body = buildMap<String, JsonElement> {
            put("markdown", JsonPrimitive(markdown))
            if (pageStarts.isNotEmpty()) put("page_starts", JsonArray(pageStarts.map(::JsonPrimitive)))
        }
        http.json("PUT", "$base/books/${PawnHttp.enc(id)}/parts/$part", paired.token, JsonObject(body), 60_000)
    }
    open fun search(words: String): List<String> = get("/search" + PawnHttp.query("q" to words)).strings("ids")
    open fun boards(): List<Pair<String, String>> = get("/boards").list("boards").map { it.str("name").orEmpty() to it.str("title").orEmpty() }
    open fun sendToBoard(board: String, annotation: String) {
        post("/boards/${PawnHttp.enc(board)}", JsonObject(mapOf("annotation_id" to JsonPrimitive(annotation))))
    }
    open fun voices(): JsonObject = get("/voices")
    open fun unpair() { post("/unpair") }

    companion object {
        fun pair(http: PawnHttp, code: String, name: String, platform: String): Paired {
            val o = http.json("POST", "/v1/devices/pair", body = JsonObject(mapOf("code" to JsonPrimitive(code), "name" to JsonPrimitive(name), "platform" to JsonPrimitive(platform))))
            return Paired(o.str("device_id") ?: error("no device id"), o.str("device_token") ?: error("no token"))
        }
    }
}
