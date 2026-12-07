package com.pawnai.assistant.recorder.ambient

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.text.Normalizer
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Candidate states (pawnai-recorder's names: they are in the JSON sidecars). */
object AmbientState {
    /** Open, not checked yet. */
    const val LISTENING = "listening"
    const val CHECKING = "checking"
    const val PROMOTED = "promoted"
    const val REJECTED = "rejected"
    /** Checker failed or unavailable: kept, promotable by hand. */
    const val UNDECIDED = "undecided"
    const val DISCARDED = "discarded"
    const val PUBLISHED = "published"
    /** Upload or publish failed: kept, promotable again. */
    const val FAILED = "failed"

    /** Kept on the phone until the retention purge. */
    val KEEP = setOf(REJECTED, UNDECIDED, DISCARDED, FAILED)
}

const val AMBIENT_KIND = "ambient"

/** One stretch of speech that may be a conversation. Mutable: the monitor owns it, the UI gets copies. */
data class Candidate(
    val id: String,
    val startedAt: String,
    var state: String = AmbientState.LISTENING,
    var label: String? = null,
    var title: String = "",
    var reason: String = "",
    var language: String = "",
    var closedAt: String? = null,
    var closeReason: String = "",
    var speechS: Double = 0.0,
    var durationS: Double = 0.0,
    var chunks: List<String> = emptyList(),
    var s3Keys: List<String> = emptyList(),
    var checks: Int = 0,
    var error: String? = null,
    val kind: String = AMBIENT_KIND,
) {
    val closed: Boolean get() = closedAt != null

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("started_at", startedAt)
        put("state", state)
        put("label", label)
        put("title", title)
        put("reason", reason)
        put("language", language)
        put("closed_at", closedAt)
        put("close_reason", closeReason)
        put("speech_s", speechS)
        put("duration_s", durationS)
        put("chunks", JsonArray(chunks.map(::JsonPrimitive)))
        put("s3_keys", JsonArray(s3Keys.map(::JsonPrimitive)))
        put("checks", checks)
        put("error", error)
        put("kind", kind)
    }

    companion object {
        private val json = Json { prettyPrint = true }

        fun encode(c: Candidate): String = json.encodeToString(JsonObject.serializer(), c.toJson())

        /** A sidecar back, or null when it is not one. */
        fun decode(text: String): Candidate? = runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
            fun list(k: String) = (o[k] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            Candidate(
                id = str("id") ?: return null,
                startedAt = str("started_at") ?: return null,
                state = str("state") ?: AmbientState.UNDECIDED,
                label = str("label"),
                title = str("title").orEmpty(),
                reason = str("reason").orEmpty(),
                language = str("language").orEmpty(),
                closedAt = str("closed_at"),
                closeReason = str("close_reason").orEmpty(),
                speechS = (o["speech_s"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                durationS = (o["duration_s"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                chunks = list("chunks"),
                s3Keys = list("s3_keys"),
                checks = (o["checks"] as? JsonPrimitive)?.intOrNull ?: 0,
                error = str("error"),
                kind = str("kind") ?: AMBIENT_KIND,
            )
        }.getOrNull()
    }
}

/** Labels for ambient sessions: path-safe (they end up in S3 keys and the diarize session id). */
object AmbientNames {
    private val SLUG_RE = Regex("[^a-z0-9]+")
    private val LABEL_RE = Regex("^[A-Za-z0-9._-]+$")
    private val STAMP = DateTimeFormatter.ofPattern("yyMMdd-HHmm")

    fun slugify(text: String?, maxLen: Int = 40): String {
        val norm = Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFKD)
            .filter { it.code < 128 }.lowercase()
        return SLUG_RE.replace(norm, "-").trim('-').take(maxLen).trimEnd('-')
    }

    fun clean(label: String?): String {
        val l = label.orEmpty().trim()
        return if (LABEL_RE.matches(l)) l else slugify(l, 80)
    }

    /** `amb-<yymmdd-HHMM>-<slug>`, or without the slug. */
    fun proposed(prefix: String, startedAt: String, slug: String?): String {
        val stamp = runCatching { OffsetDateTime.parse(startedAt) }.getOrElse { OffsetDateTime.now() }.format(STAMP)
        val s = slugify(slug)
        return if (s.isNotEmpty()) "$prefix-$stamp-$s" else "$prefix-$stamp"
    }
}
