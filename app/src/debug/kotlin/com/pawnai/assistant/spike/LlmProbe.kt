package com.pawnai.assistant.spike

import android.content.Context
import android.os.Debug
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.ToolSchemas
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.core.CoreSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Question: can an on-device LLM pick the right skill tool for utterances the fast path misses,
 * fast enough for a voice turn on this phone? For every *.litertlm in files/models/ and each
 * backend, it times engine init, then sends paraphrases with the tool schemas generated from the
 * skill SDK and checks the call through ToolSchemas.decode (the same validation the router uses).
 * Also times a short free-text answer (rephrasing / chit-chat decode speed).
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LlmProbe(private val context: Context, private val filter: String? = null, private val backendFilter: String? = null) {

    private data class Case(val lang: Lang, val text: String, val expect: String?, val slots: Map<String, Any> = emptyMap())

    private val cases = listOf(
        Case(Lang.IT, "mi serve un conto alla rovescia di sette minuti", "timer.set", mapOf("duration" to 420)),
        Case(Lang.IT, "puoi avvisarmi fra un quarto d'ora?", "timer.set", mapOf("duration" to 900)),
        Case(Lang.IT, "sai dirmi in che giorno siamo?", "clock.date"),
        Case(Lang.IT, "che ora si è fatta?", "clock.time"),
        Case(Lang.IT, "raccontami una barzelletta", null),
        Case(Lang.EN, "could you count down three minutes for me", "timer.set", mapOf("duration" to 180)),
        Case(Lang.EN, "do you know what day it is", "clock.date"),
    )

    private val registry = SkillRegistry(listOf(CoreSkill(), ClockSkill(), TimerSkill()))

    private val system = """
        Sei l'assistente vocale Pawn. Se la richiesta corrisponde a uno strumento, chiamalo con argomenti corretti.
        Copia gli argomenti con le parole dell'utente. Se nessuno strumento è adatto, rispondi brevemente senza chiamare strumenti.
        You are the Pawn voice assistant. Call a tool when the request matches one, copying arguments in the user's words.
    """.trimIndent()

    private fun tools() = ToolSchemas.forSkills(registry.skills).map { schema ->
        tool(object : OpenApiTool {
            override fun getToolDescriptionJsonString() = schema.toString()
            override fun execute(paramsJsonString: String) = "{}" // never run: automatic tool calling is off
        })
    }

    suspend fun run() = withContext(Dispatchers.Default) {
        SpikeLog.i("== LLM probe ==")
        val dir = context.getExternalFilesDir("models")!!
        val models = dir.listFiles { f -> f.name.endsWith(".litertlm") && (filter == null || f.name.contains(filter, ignoreCase = true)) }
            .orEmpty().sortedBy { it.length() }
        if (models.isEmpty()) { SpikeLog.i("no .litertlm in ${dir.absolutePath}"); return@withContext }
        for (m in models) for (backend in listOf("gpu", "cpu").filter { backendFilter == null || it == backendFilter }) {
            runCatching { runModel(m, backend) }.onFailure { SpikeLog.i("${m.name} [$backend] failed: ${it.message?.take(200)}") }
        }
    }

    private fun runModel(model: File, backendName: String) {
        val backend = if (backendName == "gpu") Backend.GPU() else Backend.CPU()
        SpikeLog.i("-- ${model.name} (${model.length() / 1_000_000} MB) on $backendName")
        com.google.ai.edge.litertlm.ExperimentalFlags.enableBenchmark = true
        val t0 = System.nanoTime()
        val engine = Engine(EngineConfig(modelPath = model.absolutePath, backend = backend, maxNumTokens = 2048, cacheDir = context.cacheDir.absolutePath))
        engine.initialize()
        SpikeLog.i("init %.1f s, PSS %d MB".format((System.nanoTime() - t0) / 1e9, Debug.getPss() / 1024))
        engine.use { e ->
            var ok = 0
            val latencies = mutableListOf<Long>()
            for (c in cases) {
                // The system prompt + tool schemas are prefilled when the conversation is created, so the
                // assistant can keep one warm and only pay for the user's words at speech end.
                val tc0 = System.nanoTime()
                val conv = e.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(system),
                        tools = tools(),
                        samplerConfig = SamplerConfig(1, 1.0, 0.0, 0),
                        automaticToolCalling = false,
                        thinkingConfig = ThinkingConfig(false),
                        maxOutputToken = 64,
                        prefillPrefaceOnInit = true,
                    ),
                )
                val warmMs = (System.nanoTime() - tc0) / 1_000_000
                conv.use {
                    val s = System.nanoTime()
                    val reply = it.sendMessage(c.text)
                    val ms = (System.nanoTime() - s) / 1_000_000
                    latencies += ms
                    val call = reply.toolCalls.firstOrNull()
                    val inv = call?.let { tc ->
                        val args = JsonObject(tc.arguments.mapValues { (_, v) -> toJson(v) })
                        ToolSchemas.decode(registry.skills, tc.name, args, c.lang, c.text)
                    }
                    val pass = when {
                        c.expect == null -> call == null
                        inv == null -> false
                        else -> inv.intentId == c.expect && c.slots.all { (k, v) -> inv.slots[k] == v }
                    }
                    if (pass) ok++
                    val b = runCatching { it.getBenchmarkInfo() }.getOrNull()
                    val text = reply.contents.contents.joinToString(" ") { ct -> (ct as? com.google.ai.edge.litertlm.Content.Text)?.text.orEmpty() }.replace('\n', ' ').take(80)
                    SpikeLog.i(
                        "%s %d ms (warm-up %d ms) | TTFT %.2f s, prefill %d tok @ %.0f tok/s, decode %d tok @ %.1f tok/s | \"%s\" → %s%s".format(
                            if (pass) "✓" else "✗", ms, warmMs, b?.timeToFirstTokenInSecond ?: -1.0, b?.lastPrefillTokenCount ?: -1, b?.lastPrefillTokensPerSecond ?: -1.0,
                            b?.lastDecodeTokenCount ?: -1, b?.lastDecodeTokensPerSecond ?: -1.0, c.text,
                            call?.let { tc -> "${tc.name}${tc.arguments}" } ?: "no tool",
                            if (call == null && text.isNotBlank()) " \"$text\"" else "",
                        ),
                    )
                }
            }
            SpikeLog.i("tool selection %d/%d, median turn %d ms".format(ok, cases.size, latencies.sorted()[latencies.size / 2]))

            // free-text answer: what a rephrased reply / small talk costs
            e.createConversation(ConversationConfig(systemInstruction = Contents.of("Rispondi in italiano, in una sola frase breve."), thinkingConfig = ThinkingConfig(false), maxOutputToken = 48)).use { conv ->
                val s = System.nanoTime()
                val r = conv.sendMessage("Che cos'è Genova?")
                val b = runCatching { conv.getBenchmarkInfo() }.getOrNull()
                val text = r.contents.contents.joinToString(" ") { ct -> (ct as? com.google.ai.edge.litertlm.Content.Text)?.text.orEmpty() }.replace('\n', ' ')
                SpikeLog.i("chat: %d ms, TTFT %.2f s, decode %.1f tok/s | \"%s\"".format((System.nanoTime() - s) / 1_000_000, b?.timeToFirstTokenInSecond ?: -1.0, b?.lastDecodeTokensPerSecond ?: -1.0, text.take(140)))
            }
        }
    }

    private fun toJson(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Number -> if (v.toDouble() == Math.floor(v.toDouble())) JsonPrimitive(v.toLong()) else JsonPrimitive(v.toDouble())
        is Boolean -> JsonPrimitive(v)
        is String -> v.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(v)
        else -> Json.parseToJsonElement(v.toString())
    }
}
