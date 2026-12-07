package com.pawnai.assistant.sdk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedReader

/** Server-sent events as (event, JSON data) pairs; non-JSON data comes as `{"raw": …}`. Comments are skipped. */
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
