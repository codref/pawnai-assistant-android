package com.pawnai.assistant.recorder.ambient

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** The checker's answer. [coherent] null: could not decide (the candidate is kept for a manual decision). */
data class Verdict(
    val coherent: Boolean?,
    val title: String = "",
    val slug: String = "",
    val language: String = "",
    val reason: String = "",
)

/** Decides whether a candidate's first minutes (16 kHz mono PCM) are a real conversation. */
fun interface AmbientCheck {
    suspend fun check(pcm: ShortArray, rate: Int): Verdict
}

/**
 * The coherence check, a port of PAWN's `ambient_check.py`: transcribe the audio in 30 s pieces
 * ([transcribe], remote ASR on the phone), then ask one LLM call ([judges], tried in order until one
 * gives a JSON verdict: edge `/intent` with [SCHEMA], then edge `/phrase` with a JSON-only prompt).
 */
class AmbientChecker(
    private val transcribe: (suspend (ShortArray) -> String?)?,
    private val judges: List<suspend (String) -> String?>,
) : AmbientCheck {
    override suspend fun check(pcm: ShortArray, rate: Int): Verdict {
        if (transcribe == null) return Verdict(null, reason = "no ASR backend")
        val text = transcript(pcm, rate)
            ?: return Verdict(null, reason = "ASR unavailable") // every piece failed: keep it for later
        val words = text.split(Regex("\\s+")).count { it.isNotEmpty() }
        if (words < MIN_WORDS) return Verdict(false, reason = "only $words words")
        val clipped = text.take(MAX_CHARS)
        for (judge in judges) {
            val raw = runCatching { judge(clipped) }.getOrNull() ?: continue
            parseVerdict(raw)?.let { return it }
        }
        return Verdict(null, reason = "no LLM verdict")
    }

    /** The pieces' text joined; null when every piece failed (null or an error from [transcribe]). */
    suspend fun transcript(pcm: ShortArray, rate: Int): String? {
        val step = (PIECE_S * rate).toInt()
        val parts = mutableListOf<String>()
        var tried = 0
        var answered = 0
        var start = 0
        while (start < pcm.size) {
            val piece = pcm.copyOfRange(start, minOf(pcm.size, start + step))
            start += step
            if (piece.size < rate) continue // < 1 s tail
            tried++
            val text = runCatching { transcribe!!(piece) }.getOrNull()?.trim() ?: continue
            answered++
            if (text.isNotEmpty()) parts += text
        }
        if (tried > 0 && answered == 0) return null
        return parts.joinToString(" ").trim()
    }

    companion object {
        /** ASR pieces: keeps each `/edge/asr` upload small. */
        const val PIECE_S = 30.0
        /** Fewer than this in ~90 s of "speech" is not a conversation. */
        const val MIN_WORDS = 25
        const val MAX_CHARS = 3000

        val SCHEMA: JsonObject = Json.parseToJsonElement(
            """{"type":"object","properties":{"coherent":{"type":"boolean"},"title":{"type":"string"},"slug":{"type":"string"},"language":{"type":"string"},"reason":{"type":"string"}},"required":["coherent","title","slug","reason"]}""",
        ).jsonObject

        const val SYSTEM =
            "You screen audio transcripts captured by an always-on desk recorder. " +
                "Decide if the transcript is a real conversation worth keeping: people talking " +
                "to each other (meeting, call, discussion, interview, planning), with several turns " +
                "and a recognisable topic. It is NOT one when it is mostly TV, radio, music lyrics, " +
                "a video playing, a single person muttering, isolated remarks, or ASR noise / gibberish. " +
                "Reply with JSON only: " +
                "{\"coherent\": true|false, \"title\": \"<3-6 word title in the transcript language>\", " +
                "\"slug\": \"<2-4 lowercase ascii words joined by hyphens>\", " +
                "\"language\": \"<iso code>\", \"reason\": \"<max 12 words>\"}."

        /** The user turn for a chat-style judge (`/edge/phrase`). */
        fun userPrompt(text: String) = "Transcript:\n$text\n\nJSON:"

        private val JSON_RE = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)

        /** The model's JSON (or text with a JSON object in it) → verdict, or null. */
        fun parseVerdict(raw: String?): Verdict? {
            val m = JSON_RE.find(raw.orEmpty()) ?: return null
            val o = runCatching { Json.parseToJsonElement(m.value).jsonObject }.getOrNull() ?: return null
            val coherent = (o["coherent"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
            fun s(k: String, max: Int) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty().trim().take(max)
            return Verdict(coherent, s("title", 80), s("slug", 60), s("language", 8), s("reason", 160))
        }
    }
}
