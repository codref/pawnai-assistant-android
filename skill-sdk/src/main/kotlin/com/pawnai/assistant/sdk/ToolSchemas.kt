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

    /**
     * Turn a model tool call into an [Invocation], or null if the name or any argument is invalid;
     * [onReject] then gets the reason ("timer.set: missing duration").
     */
    fun decode(
        skills: List<Skill>, name: String, arguments: JsonObject, lang: Lang, utterance: String,
        onReject: (String) -> Unit = {},
    ): Invocation? {
        for (skill in skills) for (intent in skill.intents) {
            if (!intent.exposeToLlm || toolName(intent.id) != name) continue
            val slots = mutableMapOf<String, Any>()
            for (spec in intent.slots) {
                val raw = arguments[spec.name]
                if (raw == null) {
                    if (!spec.required) continue
                    onReject("${intent.id}: missing ${spec.name}")
                    return null
                }
                slots[spec.name] = spec.type.decode(raw, lang) ?: run {
                    onReject("${intent.id}: bad ${spec.name} $raw")
                    return null
                }
            }
            arguments.keys.firstOrNull { k -> intent.slots.none { it.name == k } }?.let { k ->
                onReject("${intent.id}: unexpected $k")
                return null
            }
            return Invocation(skill.manifest.id, intent.id, slots, lang, utterance, Invocation.Source.TOOL_CALL)
        }
        onReject("no such tool: $name")
        return null
    }
}
