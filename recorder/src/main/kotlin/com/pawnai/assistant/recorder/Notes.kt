package com.pawnai.assistant.recorder

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A note dictated during a recording (pawnai-recorder `Note`). [at] is ISO local time; Pawn places
 * the note at `at - chunk start`, so it is anchored on the current chunk's wall start plus the session
 * offset, which makes that difference the session offset. [offsetSec] is the same offset in seconds.
 */
data class Note(val id: String, val at: String, val text: String, val offsetSec: Double) {
    fun payload(): Map<String, Any> = mapOf("id" to id, "at" to at, "text" to text, "offset_sec" to Math.round(offsetSec * 1000) / 1000.0)

    companion object {
        fun make(text: String, chunkStartMs: Long, offsetSec: Double, zone: ZoneId = ZoneId.systemDefault()): Note {
            val at = OffsetDateTime.ofInstant(Instant.ofEpochMilli(chunkStartMs + (offsetSec * 1000).toLong()), zone)
                .truncatedTo(ChronoUnit.SECONDS).toString()
            return Note(UUID.randomUUID().toString().replace("-", ""), at, text, offsetSec)
        }
    }
}

/** Notes with publish-once bookkeeping: [delta] = not yet sent; [all] = everything (end of session). */
class Notes {
    private val notes = mutableListOf<Note>()
    private val published = mutableSetOf<String>()

    @Synchronized fun add(note: Note) { notes += note }
    @Synchronized fun count() = notes.size

    @Synchronized fun delta(): List<Map<String, Any>> {
        val fresh = notes.filter { it.id !in published }
        published += fresh.map { it.id }
        return fresh.map { it.payload() }
    }

    @Synchronized fun all(): List<Map<String, Any>> {
        published += notes.map { it.id }
        return notes.map { it.payload() }
    }
}
