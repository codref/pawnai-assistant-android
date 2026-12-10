package com.pawnai.assistant.sdk

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * A typed slot. One definition drives three things: parsing spoken text on the fast path,
 * the JSON schema offered to the on-device LLM, and decoding/validating the LLM's arguments.
 */
sealed class SlotType {
    /** Parse a raw span of the (normalised) utterance. Null = this template does not match. */
    abstract fun parse(raw: String, lang: Lang): Any?
    abstract fun schema(description: String): JsonObject
    /** Decode and validate an argument produced by the LLM. Null = invalid. */
    abstract fun decode(json: JsonElement, lang: Lang): Any?
    /** The value said somewhere in a whole sentence, when that is unambiguous. Null = not found. */
    open fun find(utterance: String, lang: Lang): Any? = null

    /** Whole number. */
    data class Integer(val min: Int = 0, val max: Int = 9999) : SlotType() {
        override fun parse(raw: String, lang: Lang) = Numbers.parseWhole(raw, lang)?.takeIf { it in min..max }
        override fun schema(description: String) = buildJsonObject {
            put("type", "integer"); put("minimum", min); put("maximum", max); put("description", description)
        }
        override fun decode(json: JsonElement, lang: Lang) = (json as? JsonPrimitive)?.let { p ->
            if (p.isString) Numbers.parseWhole(p.content, lang) else p.intOrNull
        }?.takeIf { it in min..max }
    }

    /**
     * A duration, always delivered to the skill as whole seconds. The LLM is asked for the duration
     * *as spoken* ("sette minuti") and our parser does the arithmetic: small models extract spans
     * well but convert units badly (Gemma 4 E2B: "sette minuti" → 300 s).
     */
    data class Duration(val maxSeconds: Int = 24 * 3600) : SlotType() {
        override fun parse(raw: String, lang: Lang) = Numbers.parseDuration(raw, lang)?.takeIf { it <= maxSeconds }
        override fun find(utterance: String, lang: Lang) = Numbers.findDuration(utterance, lang)?.takeIf { it <= maxSeconds }
        override fun schema(description: String) = buildJsonObject {
            put("type", "string")
            put("description", "$description, copied as the user said it (e.g. \"7 minuti\", \"un'ora e mezza\", \"ten minutes\")")
        }
        override fun decode(json: JsonElement, lang: Lang): Int? {
            val p = json as? JsonPrimitive ?: return null
            val seconds = if (p.isString) {
                Numbers.parseDuration(p.content, lang) ?: Lang.entries.firstNotNullOfOrNull { Numbers.parseDuration(p.content, it) }
            } else p.intOrNull
            return seconds?.takeIf { it in 1..maxSeconds }
        }
    }

    /** One of a closed set. [options] maps the canonical value to spoken synonyms (any language). */
    data class Choice(val options: Map<String, List<String>>) : SlotType() {
        private val lookup: Map<String, String> = buildMap {
            for ((canonical, synonyms) in options) {
                put(Text.normalize(canonical), canonical)
                synonyms.forEach { put(Text.normalize(it), canonical) }
            }
        }
        override fun parse(raw: String, lang: Lang): String? {
            val n = Text.normalize(raw)
            lookup[n]?.let { return it }
            return lookup.entries
                .map { it to Text.similarity(n, it.key) }
                .filter { it.second >= 0.85 }
                .maxByOrNull { it.second }?.first?.value
        }
        override fun schema(description: String) = buildJsonObject {
            put("type", "string"); put("description", description)
            putJsonArray("enum") { options.keys.forEach { add(JsonPrimitive(it)) } }
        }
        override fun decode(json: JsonElement, lang: Lang) =
            (json as? JsonPrimitive)?.contentOrNull?.let { v -> options.keys.firstOrNull { it == v } ?: parse(v, lang) }
    }

    /** Free text (a name, a query). */
    data class FreeText(val maxLength: Int = 80) : SlotType() {
        override fun parse(raw: String, lang: Lang) = raw.trim().takeIf { it.isNotEmpty() && it.length <= maxLength }
        override fun schema(description: String) = buildJsonObject {
            put("type", "string"); put("maxLength", maxLength); put("description", description)
        }
        override fun decode(json: JsonElement, lang: Lang) =
            (json as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= maxLength }
    }
}

data class SlotSpec(
    val name: String,
    val type: SlotType,
    val description: String,
    val required: Boolean = true,
    /** The question when the user left this required slot out ("Per quanto tempo?"). Empty = never asked. */
    val ask: Map<Lang, String> = emptyMap(),
)
