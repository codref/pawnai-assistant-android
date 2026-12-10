package com.pawnai.assistant.edge

import com.pawnai.assistant.brain.Selection
import com.pawnai.assistant.brain.ToolSelector
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.ToolSchemas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The server's small LLM as a tool selector (`POST /v1/pawn/edge/intent`): it picks one of the
 * skills' intents, with slots, under a JSON schema built from the same [ToolSchemas] the on-device
 * model gets. "unknown" or any failure is a [Selection.None] with the reason, so the reply chain moves on; failures trip
 * [gate]. Port of the Linux `RemoteIntentLLM` (`commands/llm.py` prompt and schema).
 */
class RemoteToolSelector(
    private val client: () -> EdgeClient,
    private val gate: RemoteGate,
    private val model: () -> String? = { null },
) : ToolSelector {
    /** The model that answered last (for the Brain screen). */
    @Volatile var lastModel: String? = null
        private set

    override suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Selection? {
        gate.unavailable(EdgeRole.LLM)?.let { return Selection.None(it) }
        val skills = registry.skills
        val reply = try {
            withContext(Dispatchers.IO) { client().intent(systemPrompt(skills), utterance, schema(skills), model()) }
        } catch (e: EdgeException) {
            gate.failed(EdgeRole.LLM, e)
            return Selection.None("failed: ${e.message}")
        }
        gate.ok(EdgeRole.LLM)
        lastModel = reply.model
        var why = "declined"
        return parse(reply.content, skills, lang, utterance) { why = it }?.let { Selection.Call(it) } ?: Selection.None(why)
    }

    companion object {
        const val UNKNOWN = "unknown"

        private const val HEADER =
            "You are the command parser of a voice assistant. The user speaks Italian, English or another language " +
                "(the intents and slots stay the same in every language); the text comes from speech recognition and " +
                "may contain mistakes. Reply with ONE JSON object: the intent plus only the slots the user mentioned. " +
                "If no intent fits, reply {\"intent\": \"unknown\"}."

        fun exposed(skills: List<Skill>) = skills.flatMap { it.intents }.filter { it.exposeToLlm }

        fun systemPrompt(skills: List<Skill>): String = buildString {
            append(HEADER).append("\n\nIntents:\n")
            for (i in exposed(skills)) {
                append("- ").append(i.id).append(": ").append(i.description)
                if (i.slots.isNotEmpty()) append(" (slots: ").append(i.slots.joinToString(", ") { "${it.name}: ${it.description}" }).append(')')
                append('\n')
            }
            append("- ").append(UNKNOWN).append(": anything else\n")
        }

        fun schema(skills: List<Skill>): JsonObject = buildJsonObject {
            put("anyOf", buildJsonArray {
                for (i in exposed(skills)) add(branch(i.id, i.slots.associate { it.name to it.type.schema(it.description) }))
                add(branch(UNKNOWN, emptyMap()))
            })
        }

        private fun branch(intent: String, slots: Map<String, JsonObject>) = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("intent") { put("const", intent) }
                slots.forEach { (k, v) -> put(k, v) }
            }
            putJsonArray("required") { add(JsonPrimitive("intent")) }
            put("additionalProperties", false)
        }

        /** The model's JSON → a validated invocation; null (and [onReject] the reason) for unknown, invalid or not exposed. */
        fun parse(
            content: String, skills: List<Skill>, lang: Lang, utterance: String, onReject: (String) -> Unit = {},
        ): com.pawnai.assistant.sdk.Invocation? {
            val o = runCatching { Json.parseToJsonElement(content) as? JsonObject }.getOrNull()
            val intent = (o?.get("intent") as? JsonPrimitive)?.contentOrNull
            if (o == null || intent == null) { onReject("not an intent: ${content.take(80)}"); return null }
            if (intent == UNKNOWN) { onReject(UNKNOWN); return null }
            val args = JsonObject(o.filterKeys { it != "intent" }.filterValues { it !is JsonNull })
            return ToolSchemas.decode(skills, ToolSchemas.toolName(intent), args, lang, utterance, onReject)
        }
    }
}
