package com.pawnai.assistant.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Something played on this phone: a library item ([KIND_MEDIA], [id] = item id) or a radio station
 * ([KIND_RADIO], [id] = TuneIn guide id). Stream URLs are never kept: library links are signed and
 * expire, station URLs rotate; a replay resolves them afresh.
 */
data class HistoryEntry(
    val kind: String,
    val id: String,
    val title: String,
    val artist: String = "",
    val collection: String = "",
    val logo: String = "",
    val positionS: Double = 0.0,
    val durationS: Double = 0.0,
    val playedAt: Long = 0L,
) {
    val radio get() = kind == KIND_RADIO
    val key get() = "$kind:$id"

    companion object {
        const val KIND_MEDIA = "media"
        const val KIND_RADIO = "radio"
    }
}

/** What this phone played, newest first (at most [MAX]); prefs file "playback_history". */
class PlayHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("playback_history", Context.MODE_PRIVATE)
    private val _entries = MutableStateFlow(decode(prefs.getString(KEY_ENTRIES, null)))
    val entries: StateFlow<List<HistoryEntry>> = _entries.asStateFlow()

    /** Item ids of the last library queue, in order (replay the whole queue). */
    var lastQueue: List<String>
        get() = prefs.getString(KEY_QUEUE, "").orEmpty().split(',').filter { it.isNotBlank() }
        set(ids) { prefs.edit().putString(KEY_QUEUE, ids.joinToString(",")).apply() }

    /** Put [entry] on top, replacing the same item or station; position and length keep their last known values. */
    @Synchronized
    fun touch(entry: HistoryEntry) {
        val now = entry.copy(playedAt = entry.playedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
        _entries.value = merge(_entries.value, now)
        prefs.edit().putString(KEY_ENTRIES, encode(_entries.value)).apply()
    }

    /** Update the position of [kind]:[id] without moving it. */
    @Synchronized
    fun progress(kind: String, id: String, positionS: Double, durationS: Double) {
        val list = _entries.value
        val i = list.indexOfFirst { it.kind == kind && it.id == id }.takeIf { it >= 0 } ?: return
        val updated = list.toMutableList().also {
            it[i] = it[i].copy(positionS = positionS.coerceAtLeast(0.0), durationS = durationS.takeIf { d -> d > 0 } ?: it[i].durationS)
        }
        _entries.value = updated
        prefs.edit().putString(KEY_ENTRIES, encode(updated)).apply()
    }

    @Synchronized
    fun remove(key: String) {
        _entries.value = _entries.value.filterNot { it.key == key }
        prefs.edit().putString(KEY_ENTRIES, encode(_entries.value)).apply()
    }

    companion object {
        const val MAX = 50
        private const val KEY_ENTRIES = "entries"
        private const val KEY_QUEUE = "last_queue"

        fun merge(list: List<HistoryEntry>, entry: HistoryEntry): List<HistoryEntry> {
            val old = list.firstOrNull { it.key == entry.key }
            val merged = if (old == null) entry else entry.copy(
                positionS = entry.positionS.takeIf { it > 0 } ?: old.positionS,
                durationS = entry.durationS.takeIf { it > 0 } ?: old.durationS,
                logo = entry.logo.ifEmpty { old.logo },
            )
            return (listOf(merged) + list.filterNot { it.key == entry.key }).take(MAX)
        }

        fun encode(list: List<HistoryEntry>): String = buildJsonArray {
            list.forEach { e ->
                add(buildJsonObject {
                    put("k", e.kind); put("id", e.id); put("t", e.title); put("a", e.artist); put("c", e.collection)
                    put("l", e.logo); put("p", e.positionS); put("d", e.durationS); put("at", e.playedAt)
                })
            }
        }.toString()

        fun decode(raw: String?): List<HistoryEntry> = runCatching {
            (Json.parseToJsonElement(raw ?: return emptyList()) as JsonArray).mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                HistoryEntry(
                    kind = o.s("k") ?: return@mapNotNull null,
                    id = o.s("id") ?: return@mapNotNull null,
                    title = o.s("t").orEmpty(), artist = o.s("a").orEmpty(), collection = o.s("c").orEmpty(), logo = o.s("l").orEmpty(),
                    positionS = (o["p"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                    durationS = (o["d"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                    playedAt = (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
                )
            }
        }.getOrDefault(emptyList())

        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
