package com.pawnai.assistant.sdk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
            putJsonArray("required") { intent.slots.filter { it.required }.forEach { add(JsonPrimitive(it.name)) } }
        }
    }

    fun forSkills(skills: List<Skill>): JsonArray = buildJsonArray {
        skills.flatMap { it.intents }.filter { it.exposeToLlm }.forEach { add(forIntent(it)) }
    }

    /** What a model's tool call amounts to. */
    sealed interface Decoded {
        data class Ok(val invocation: Invocation) : Decoded
        /** The right shape, but required [slot] is missing or unusable; [invocation] has the others. */
        data class Incomplete(val invocation: Invocation, val slot: SlotSpec, val why: String) : Decoded
        data class Bad(val why: String) : Decoded
    }

    /** Turn a model tool call into an [Invocation], or null if the name or any argument is invalid. */
    fun decode(skills: List<Skill>, name: String, arguments: JsonObject, lang: Lang, utterance: String): Invocation? =
        (read(skills, name, arguments, lang, utterance) as? Decoded.Ok)?.invocation

    /**
     * [decode] with the reason when it fails. A required slot the model left out or garbled is looked
     * for in the [utterance] itself first. A bad optional slot rejects the call: dropping it could
     * widen the command ("stop sharing my location" → stop sharing everything).
     */
    fun read(skills: List<Skill>, name: String, arguments: JsonObject, lang: Lang, utterance: String): Decoded {
        for (skill in skills) for (intent in skill.intents) {
            if (!intent.exposeToLlm || toolName(intent.id) != name) continue
            arguments.keys.firstOrNull { k -> intent.slot(k) == null }?.let { return Decoded.Bad("${intent.id}: unexpected $it") }
            val slots = mutableMapOf<String, Any>()
            var open: Pair<SlotSpec, String>? = null
            for (spec in intent.slots) {
                val raw = arguments[spec.name]
                if (raw == null && !spec.required) continue
                val value = raw?.let { spec.type.decode(it, lang) } ?: if (spec.required) spec.type.find(utterance, lang) else null
                if (value != null) { slots[spec.name] = value; continue }
                val why = if (raw == null) "${intent.id}: missing ${spec.name}" else "${intent.id}: bad ${spec.name} $raw"
                if (!spec.required || open != null) return Decoded.Bad(why)
                open = spec to why
            }
            val call = Invocation(skill.manifest.id, intent.id, slots, lang, utterance, Invocation.Source.TOOL_CALL)
            return open?.let { (spec, why) -> Decoded.Incomplete(call, spec, why) } ?: Decoded.Ok(call)
        }
        return Decoded.Bad("no such tool: $name")
    }
}
