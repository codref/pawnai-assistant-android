package com.pawnai.assistant.llm

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import com.pawnai.assistant.brain.Selection
import com.pawnai.assistant.brain.ToolSelector
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.ToolSchemas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/**
 * Gemma 4 E2B (LiteRT-LM, CPU) as the fallback for fast-path misses (SPIKE-RESULTS: 7/7, ~2.6 s).
 * The system prompt + tool schemas are prefilled in a *warm* conversation ahead of time, so a turn
 * only pays for the user's words; each turn uses a fresh conversation (no history leakage between
 * commands) and the next one is warmed in the background.
 */
class GemmaToolSelector(
    private val context: Context,
    private val model: File,
    private val registry: SkillRegistry,
) : ToolSelector, Closeable {
    // Background priority: model load and conversation warm-up (several seconds of CPU on a cold
    // start) must never starve the audio loop that is listening at the same time.
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "pawn-llm")
    }.asCoroutineDispatcher()

    /** True once a warm conversation is ready, i.e. an LLM turn costs ~2.6 s and not ~8 s. */
    val ready = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private var engine: Engine? = null
    private var warm: Deferred<Conversation>? = null

    private val system = """
        Sei l'assistente vocale Pawn. Se la richiesta corrisponde a uno strumento, chiamalo con argomenti corretti.
        Copia gli argomenti con le parole dell'utente. Se nessuno strumento è adatto, rispondi brevemente, in una o due frasi, nella lingua dell'utente.
        You are the Pawn voice assistant. Call a tool when the request matches one, copying arguments in the user's words.
    """.trimIndent()

    /** Load the model and prepare a warm conversation (call when a session starts). */
    fun prewarm() {
        if (warm == null) warm = scope.async { newConversation().also { ready.value = true } }
    }

    private fun ensureEngine(): Engine = engine ?: run {
        val t0 = System.nanoTime()
        Engine(EngineConfig(modelPath = model.absolutePath, backend = Backend.CPU(), maxNumTokens = 2048, cacheDir = context.cacheDir.absolutePath))
            .also { it.initialize(); engine = it; Log.i(TAG, "engine ready in ${(System.nanoTime() - t0) / 1_000_000} ms") }
    }

    private fun newConversation(): Conversation {
        val t0 = System.nanoTime()
        val tools = ToolSchemas.forSkills(registry.skills).map { schema ->
            tool(object : OpenApiTool {
                override fun getToolDescriptionJsonString() = schema.toString()
                override fun execute(paramsJsonString: String) = "{}"
            })
        }
        return ensureEngine().createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system),
                tools = tools,
                samplerConfig = SamplerConfig(1, 1.0, 0.0, 0),
                automaticToolCalling = false,
                thinkingConfig = ThinkingConfig(false),
                maxOutputToken = 96,
                prefillPrefaceOnInit = true,
            ),
        ).also { Log.i(TAG, "warm conversation in ${(System.nanoTime() - t0) / 1_000_000} ms") }
    }

    override suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Selection? = withContext(thread) {
        val conv = runCatching { (warm ?: scope.async { newConversation() }).await() }.getOrElse {
            Log.w(TAG, "LLM unavailable", it); warm = null; return@withContext Selection.None("failed to load: ${it.message}")
        }
        warm = null
        ready.value = false
        val t0 = System.nanoTime()
        try {
            val reply = conv.sendMessage(utterance)
            Log.i(TAG, "turn in ${(System.nanoTime() - t0) / 1_000_000} ms: ${reply.toolCalls.map { it.name to it.arguments }}")
            val call = reply.toolCalls.firstOrNull()
            if (call != null) {
                val args = JsonObject(call.arguments.mapValues { (_, v) -> json(v) })
                var why = "declined"
                ToolSchemas.decode(registry.skills, call.name, args, lang, utterance) { why = it }?.let { Selection.Call(it) }
                    ?: Selection.None(why)
            } else {
                val text = reply.contents.contents.filterIsInstance<Content.Text>().joinToString(" ") { it.text }.trim()
                text.takeIf { it.isNotEmpty() }?.let { Selection.Reply(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "LLM turn failed", e); Selection.None("failed: ${e.message}")
        } finally {
            conv.close()
            warm = scope.async { newConversation().also { ready.value = true } }
        }
    }

    private fun json(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Number -> if (v.toDouble() % 1.0 == 0.0) JsonPrimitive(v.toLong()) else JsonPrimitive(v.toDouble())
        is Boolean -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    override fun close() {
        scope.async { warm?.let { runCatching { it.await().close() } }; engine?.close(); engine = null }
    }

    companion object {
        private const val TAG = "PawnLlm"
        const val MODEL_FILE = "gemma-4-E2B-it.litertlm"
        fun modelFile(context: Context) = File(context.getExternalFilesDir("models"), MODEL_FILE)
    }
}
