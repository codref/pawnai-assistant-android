package com.pawnai.assistant.sdk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Function-calling schemas generated from the intents, plus strict decoding of the model's calls.
 * The same [SlotType]s validate both the fast path and the LLM, so a skill cannot receive a slot
 * value it did not declare.
 */
object ToolSchemas {
    fun toolName(intentId: String) = intentId.replace('.', '_')

    fun forIntent(intent: IntentSpec): JsonObject = buildJsonObject {
        put("name", toolName(intent.id))
        put("description", intent.description)
        putJsonObject("parameters") {
            put("type", "object")
            putJsonObject("properties") {
                intent.slots.forEach { put(it.name, it.type.schema(it.description)) }
            }
            putJsonArray("required") { intent.slots.filter { it.required }.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.name)) } }
        }
    }

    fun forSkills(skills: List<Skill>): JsonArray = buildJsonArray {
        skills.flatMap { it.intents }.filter { it.exposeToLlm }.forEach { add(forIntent(it)) }
    }

    /** Turn a model tool call into an [Invocation], or null if the name or any argument is invalid. */
    fun decode(skills: List<Skill>, name: String, arguments: JsonObject, lang: Lang, utterance: String): Invocation? {
        for (skill in skills) for (intent in skill.intents) {
            if (!intent.exposeToLlm || toolName(intent.id) != name) continue
            val slots = mutableMapOf<String, Any>()
            for (spec in intent.slots) {
                val raw = arguments[spec.name]
                if (raw == null) { if (spec.required) return null else continue }
                slots[spec.name] = spec.type.decode(raw, lang) ?: return null
            }
            if (arguments.keys.any { k -> intent.slots.none { it.name == k } }) return null
            return Invocation(skill.manifest.id, intent.id, slots, lang, utterance, Invocation.Source.TOOL_CALL)
        }
        return null
    }
}
