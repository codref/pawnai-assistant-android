package com.pawnai.assistant.playback

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.pawnai.assistant.player.QueueState
import com.pawnai.assistant.player.QueueWire
import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.list
import com.pawnai.assistant.sdk.num
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Where the user got to in an item while the server could not be told. */
data class Heard(val itemId: String, val positionS: Double, val finished: Boolean, val seconds: Double?, val title: String)

/** What survives the app being closed. */
data class SavedQueue(
    val queue: QueueState = QueueState(),
    /** Changed here while the server could not be reached. */
    val dirty: Boolean = false,
    val heard: List<Heard> = emptyList(),
)

/** The queue on disk, so a restart comes back to the same track and second. */
class QueueStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "player_queue.json"))

    fun load(): SavedQueue = runCatching {
        if (!file.baseFile.exists()) return SavedQueue()
        val o = Json.parseToJsonElement(String(file.readFully())).jsonObject
        SavedQueue(
            queue = QueueWire.state(o.obj("queue") ?: JsonObject(emptyMap())).copy(playing = false),
            dirty = o.bool("dirty") ?: false,
            heard = o.list("heard").mapNotNull { h ->
                Heard(h.str("id") ?: return@mapNotNull null, h.num("at") ?: 0.0, h.bool("finished") ?: false, h.num("seconds"), h.str("title").orEmpty())
            },
        )
    }.onFailure { Log.w("PawnQueue", "saved queue: ${it.message}") }.getOrDefault(SavedQueue())

    @Synchronized
    fun save(s: SavedQueue) {
        val o = buildJsonObject {
            put("queue", QueueWire.json(s.queue))
            put("dirty", s.dirty)
            put("heard", buildJsonArray {
                s.heard.forEach { h ->
                    add(buildJsonObject {
                        put("id", h.itemId); put("at", h.positionS); put("finished", h.finished); h.seconds?.let { put("seconds", it) }; put("title", h.title)
                    })
                }
            })
        }
        val out = file.startWrite()
        runCatching { out.write(o.toString().toByteArray()); file.finishWrite(out) }.onFailure { file.failWrite(out) }
    }
}
