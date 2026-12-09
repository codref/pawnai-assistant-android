package com.pawnai.assistant.phonebridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The `pawn-block` map fences pawn-server answers carry (pawnai `pawn_server/core/places.py`):
 *
 *     ```pawn-block
 *     {"type":"map","title":"…","device":"<id>","trace":{"from":"…","to":null},"points":[{"lat":…,"lon":…,"label":"…","kind":"parking"}]}
 *     ```
 *
 * The trace itself is not in the block: fetch it with [PhoneBridgeClient.places] when the block names
 * this phone. Other block types are left as text.
 */
data class MapPoint(val lat: Double, val lon: Double, val label: String? = null, val kind: String? = null)

data class MapBlock(
    val title: String? = null,
    val device: String? = null,
    val from: String? = null,
    val to: String? = null,
    val points: List<MapPoint> = emptyList(),
)

sealed interface ChatSegment {
    data class Text(val md: String) : ChatSegment
    data class Map(val block: MapBlock) : ChatSegment
}

/** `GET /v1/devices/{id}/places`, the parts the phone draws. */
data class PlacesData(
    val tileUrl: String?,
    val path: List<List<Pair<Double, Double>>>,
    val marks: List<MapPoint>,
    val distanceM: Long,
    val steps: Long,
)

object MapBlocks {
    private val FENCE = Regex("^```pawn-block[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n```[ \\t]*$", RegexOption.MULTILINE)
    private val json = Json { ignoreUnknownKeys = true }

    /** Markdown and map blocks in order; a fence that is not a valid map stays in the text. */
    fun split(md: String): List<ChatSegment> {
        if (!md.contains("```pawn-block")) return listOf(ChatSegment.Text(md))
        val out = ArrayList<ChatSegment>()
        var last = 0
        for (m in FENCE.findAll(md)) {
            val block = parse(m.groupValues[1]) ?: continue
            if (m.range.first > last) out += ChatSegment.Text(md.substring(last, m.range.first))
            out += ChatSegment.Map(block)
            last = m.range.last + 1
        }
        if (last < md.length) out += ChatSegment.Text(md.substring(last))
        return out.filter { it !is ChatSegment.Text || it.md.isNotBlank() }
    }

    fun parse(raw: String): MapBlock? {
        val o = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        if (o.str("type") != "map") return null
        val points = (o["points"] as? JsonArray).orEmpty().mapNotNull { point(it) }
        val device = o.str("device")?.ifBlank { null }
        val trace = o["trace"] as? JsonObject
        val from = trace?.str("from")?.ifBlank { null }?.takeIf { device != null }
        if (points.isEmpty() && from == null) return null
        return MapBlock(o.str("title")?.ifBlank { null }, device, from, trace?.str("to")?.ifBlank { null }, points)
    }

    fun places(o: JsonObject): PlacesData {
        val path = (o["path"] as? JsonArray).orEmpty().map { seg ->
            (seg as? JsonArray).orEmpty().mapNotNull { p ->
                val a = p as? JsonArray ?: return@mapNotNull null
                val lat = a.getOrNull(0)?.num() ?: return@mapNotNull null
                val lon = a.getOrNull(1)?.num() ?: return@mapNotNull null
                lat to lon
            }
        }.filter { it.isNotEmpty() }
        val totals = o["totals"] as? JsonObject
        return PlacesData(
            tileUrl = (o["tiles"] as? JsonObject)?.str("url")?.ifBlank { null },
            path = path,
            marks = (o["marks"] as? JsonArray).orEmpty().mapNotNull { point(it) },
            distanceM = (totals?.get("distance_m") as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0,
            steps = (totals?.get("steps") as? JsonPrimitive)?.longOrNull ?: 0,
        )
    }

    private fun point(e: JsonElement): MapPoint? {
        val p = e as? JsonObject ?: return null
        val lat = p["lat"]?.num() ?: return null
        val lon = p["lon"]?.num() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return MapPoint(lat, lon, p.str("label")?.ifBlank { null }, p.str("kind")?.ifBlank { null })
    }

    private fun JsonElement.num(): Double? =
        (this as? JsonPrimitive)?.takeIf { !it.isString && it.booleanOrNull == null }?.doubleOrNull?.takeIf { it.isFinite() }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
