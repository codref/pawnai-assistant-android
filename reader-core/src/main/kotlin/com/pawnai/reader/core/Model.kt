package com.pawnai.reader.core

import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.num
import com.pawnai.assistant.sdk.obj
import com.pawnai.assistant.sdk.str
import com.pawnai.assistant.sdk.strings
import kotlinx.serialization.json.JsonObject

/** A library article, as the server lists it, and what of it is on this device. */
data class Item(
    val id: String,
    val url: String,
    val title: String,
    val site: String,
    val author: String,
    val published: String,
    val status: String,
    val collection: String,
    val tags: List<String>,
    val summary: String,
    val keyPoints: List<String>,
    val why: String,
    val minutes: Int,
    val savedAt: String,
    val narration: String,
    val hasAudio: Boolean,
    val audioRev: String,
    val audioSeconds: Double,
    val playPosition: Double,
    val textRev: String,
    val rev: String,
    val readPos: Int,
    val readTotal: Int,
    /** When it was last read here or finished, "" for never. */
    val lastRead: String,
    // On this device:
    val savedText: String = "",
    val savedAudio: String = "",
    val marks: Int = 0,
    /** Taken off this reader by the user: it stays in Pawn, and a sync does not bring it back. */
    val removed: Boolean = false,
    /** Listed, but its text is kept off this device until the user wants it again. */
    val listOnly: Boolean = false,
) {
    val onDevice: Boolean get() = savedText.isNotEmpty()
    val stale: Boolean get() = onDevice && savedText != textRev
    val audioHere: Boolean get() = savedAudio.isNotEmpty()
    val progress: Float get() = if (readTotal <= 0) 0f else (readPos.toFloat() / readTotal).coerceIn(0f, 1f)
    /** How much of it is read: all of it once it is marked so, wherever the last page was. */
    val readShare: Float get() = if (status == "unread") progress else 1f
    val narrating: Boolean get() = narration in setOf("queued", "writing", "loading voice") || narration.startsWith("speaking")

    companion object {
        fun of(o: JsonObject, savedText: String = "", savedAudio: String = "", marks: Int = 0, removed: Boolean = false, listOnly: Boolean = false): Item {
            fun s(k: String) = o.str(k).orEmpty()
            val pos = o.obj("read_pos")
            return Item(
                s("id"), s("url"), s("title").ifBlank { s("url") }, s("site"), s("author"), s("published").take(10), s("status").ifBlank { "unread" },
                s("collection"), o.strings("tags"), s("summary"), o.strings("key_points"), s("why"), o.int("reading_minutes") ?: 0, s("saved_at"),
                s("narration_status"), o.bool("has_audio") ?: false, s("audio_rev"), o.num("audio_seconds") ?: 0.0, o.num("play_position_s") ?: 0.0,
                s("text_rev"), s("rev"), pos?.int("offset") ?: 0, pos?.int("total") ?: 0, maxOf(pos?.str("at").orEmpty(), s("read_at")),
                savedText, savedAudio, marks, removed, listOnly,
            )
        }
    }
}

/** A mark on an article: a highlight, a note, handwriting, or several of these. */
data class Annotation(
    val id: String,
    val itemId: String,
    val anchor: TextAnchor?,
    val body: String = "",
    val color: String = HIGHLIGHT,
    val ink: Ink? = null,
    val inkState: String = "none",
    val answerState: String = "none",
    val answer: String = "",
    val createdAt: String = "",
    /** "" until the server has it. */
    val rev: String = "",
    /** Not sent yet. */
    val pending: Boolean = false,
) {
    /** Only a margin note, whose passage is not highlighted. */
    val noteOnly: Boolean get() = color == NOTE
    /** Its ink stands on a printed page of a PDF, where it was written. */
    val printed: Boolean get() = ink != null && anchor?.pdfPage != null
    /** Its ink stands on a post-it. */
    val slip: Boolean get() = ink?.slip == true && !printed

    companion object {
        /** The portal's yellow, and its blue: that is how each shows there. */
        const val HIGHLIGHT = "yellow"
        const val NOTE = "blue"

        fun of(o: JsonObject, pending: Boolean = false) = Annotation(
            id = o.str("id").orEmpty(), itemId = o.str("item_id").orEmpty(), anchor = TextAnchor.of(o.obj("anchor")), body = o.str("body_md").orEmpty(),
            color = o.str("color").orEmpty(), ink = Ink.of(o.obj("strokes")), inkState = o.str("ink_state") ?: "none",
            answerState = o.str("answer_state") ?: "none", answer = o.str("answer_md").orEmpty(), createdAt = o.str("created_at").orEmpty(),
            rev = o.str("rev").orEmpty(), pending = pending,
        )
    }
}

data class ArticleText(val markdown: String, val notes: String, val narration: String)
