package com.pawnai.assistant.recorder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** One take in the history: what it was, how it ended, where its audio is. */
data class TakeRecord(
    val sessionId: String,
    val label: String,
    /** Wall time the take started (ms). */
    val startedAt: Long,
    val durationSec: Double = 0.0,
    val chunks: Int = 0,
    /** Chunks uploaded to S3 (or queued). */
    val uploaded: Int = 0,
    /** Chunks kept on the phone only (no S3). */
    val local: Int = 0,
    val notes: Int = 0,
    val live: Boolean = false,
    /** All of the take's transcription jobs went out. */
    val published: Boolean = false,
    /** Still running (or the app died during it: see [TakeHistory.load]). */
    val recording: Boolean = false,
    val interrupted: Boolean = false,
    val lastError: String? = null,
    /** The gain the take started with, e.g. "auto ≤18 dB" or "+12 dB". */
    val gain: String = "",
    /** Folder of the chunk files on the phone. */
    val dir: String = "",
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("label", label)
        put("started_at", startedAt)
        put("duration_s", durationSec)
        put("chunks", chunks)
        put("uploaded", uploaded)
        put("local", local)
        put("notes", notes)
        put("live", live)
        put("published", published)
        put("recording", recording)
        put("interrupted", interrupted)
        put("last_error", lastError)
        put("gain", gain)
        put("dir", dir)
    }

    companion object {
        fun fromJson(o: JsonObject): TakeRecord? {
            fun p(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }
            return TakeRecord(
                sessionId = p("session_id")?.contentOrNull ?: return null,
                label = p("label")?.contentOrNull.orEmpty(),
                startedAt = p("started_at")?.longOrNull ?: 0L,
                durationSec = p("duration_s")?.doubleOrNull ?: 0.0,
                chunks = p("chunks")?.intOrNull ?: 0,
                uploaded = p("uploaded")?.intOrNull ?: 0,
                local = p("local")?.intOrNull ?: 0,
                notes = p("notes")?.intOrNull ?: 0,
                live = p("live")?.booleanOrNull ?: false,
                published = p("published")?.booleanOrNull ?: false,
                recording = p("recording")?.booleanOrNull ?: false,
                interrupted = p("interrupted")?.booleanOrNull ?: false,
                lastError = p("last_error")?.contentOrNull,
                gain = p("gain")?.contentOrNull.orEmpty(),
                dir = p("dir")?.contentOrNull.orEmpty(),
            )
        }

        /** The record for a take as it stands. */
        fun of(s: RecordingSnapshot, startedAt: Long, gain: String, dir: String) = TakeRecord(
            sessionId = s.sessionId, label = s.label, startedAt = startedAt, durationSec = s.elapsedSec,
            chunks = s.chunks.size,
            uploaded = s.chunks.count { it.status == ChunkStatus.UPLOADED || it.status == ChunkStatus.QUEUED },
            local = s.chunks.count { it.status == ChunkStatus.LOCAL },
            notes = s.notes, live = s.live, published = s.published, recording = s.recording,
            lastError = s.lastError, gain = gain, dir = dir,
        )
    }
}

/**
 * The takes recorded on this phone, newest first, in one JSON file ([file]). A take is written when it
 * starts and again when it stops; one still marked recording when the history is loaded (the app was
 * killed during it) becomes [TakeRecord.interrupted].
 */
class TakeHistory(private val file: File, private val maxEntries: Int = 500) {
    private val _takes = MutableStateFlow(load())
    val takes: StateFlow<List<TakeRecord>> = _takes.asStateFlow()

    @Synchronized fun upsert(r: TakeRecord) {
        val rest = _takes.value.filter { it.sessionId != r.sessionId }
        _takes.value = (listOf(r) + rest).sortedByDescending { it.startedAt }.take(maxEntries)
        save()
    }

    /** Forget a take; with [deleteAudio] its chunk files on the phone go too. */
    @Synchronized fun remove(sessionId: String, deleteAudio: Boolean) {
        val r = _takes.value.firstOrNull { it.sessionId == sessionId } ?: return
        if (deleteAudio) audioFiles(r).forEach { it.delete() }
        _takes.value = _takes.value - r
        save()
    }

    /** The take's chunk files still on the phone. */
    fun audioFiles(r: TakeRecord): List<File> {
        if (r.dir.isBlank()) return emptyList()
        return File(r.dir).listFiles { f -> f.name.startsWith(r.sessionId + "_") }?.sortedBy { it.name } ?: emptyList()
    }

    private fun load(): List<TakeRecord> = runCatching {
        if (!file.exists()) return emptyList()
        Json.parseToJsonElement(file.readText()).jsonObject["takes"]?.jsonArray
            ?.mapNotNull { runCatching { TakeRecord.fromJson(it.jsonObject) }.getOrNull() }
            ?.map { if (it.recording) it.copy(recording = false, interrupted = true) else it }
            ?.sortedByDescending { it.startedAt }
            .orEmpty()
    }.getOrElse {
        RecorderLog.w("take history unreadable (${it.message}), starting a new one")
        emptyList()
    }

    private fun save() {
        val doc = buildJsonObject { put("takes", JsonArray(_takes.value.map { it.toJson() })) }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(JsonObject.serializer(), doc))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { RecorderLog.e("saving the take history failed", it) }
    }

    private companion object {
        val json = Json { prettyPrint = false }
    }
}
