package com.pawnai.assistant.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The three ways Pawn can speak. Which ones are used, and in what order, is the user's choice. */
enum class EngineId(val title: String, val blurb: String) {
    SERVER("pawn-server Kokoro", "Natural Kokoro voices, synthesized on your pawn-server. Needs the server."),
    GOOGLE("Google voice", "Android's text-to-speech. Instant, works offline."),
    KOKORO("Kokoro on this phone", "Kokoro voices with no server. Slower than real time on this phone."),
}

/** How one engine should sound. [voice] null = the engine's default. [pitch] is honoured by Google only. */
data class EngineVoice(val voice: String? = null, val voiceEn: String? = null, val speed: Float = 1f, val pitch: Float = 1f)

data class VoiceConfig(
    val order: List<EngineId> = listOf(EngineId.SERVER, EngineId.GOOGLE, EngineId.KOKORO),
    val enabled: Set<EngineId> = EngineId.entries.toSet(),
    val engines: Map<EngineId, EngineVoice> = mapOf(
        EngineId.SERVER to EngineVoice(voice = "im_nicola"),
        EngineId.GOOGLE to EngineVoice(),
        EngineId.KOKORO to EngineVoice(voice = "im_nicola"),
    ),
) {
    /** The engines to try, in priority order. */
    val chain: List<EngineId> get() = order.filter { it in enabled }
    fun of(id: EngineId) = engines[id] ?: EngineVoice()
}

/** Voice preferences, persisted in SharedPreferences and observable by the setup screen. */
class VoiceSettings(context: Context) {
    private val prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<VoiceConfig> = _config.asStateFlow()
    val current: VoiceConfig get() = _config.value

    fun update(f: (VoiceConfig) -> VoiceConfig) {
        val next = f(_config.value)
        _config.value = next
        save(next)
    }

    fun move(id: EngineId, delta: Int) = update { c ->
        val list = c.order.toMutableList()
        val i = list.indexOf(id)
        val j = (i + delta).coerceIn(0, list.lastIndex)
        if (i >= 0 && i != j) { list.removeAt(i); list.add(j, id) }
        c.copy(order = list)
    }

    fun setEnabled(id: EngineId, on: Boolean) = update { c -> c.copy(enabled = if (on) c.enabled + id else c.enabled - id) }
    fun setVoice(id: EngineId, f: (EngineVoice) -> EngineVoice) = update { c -> c.copy(engines = c.engines + (id to f(c.of(id)))) }

    private fun load(): VoiceConfig {
        val d = VoiceConfig()
        if (!prefs.contains("order")) return d
        val order = prefs.getString("order", "")!!.split(',').mapNotNull { n -> EngineId.entries.find { it.name == n } }
        val full = order + EngineId.entries.filter { it !in order }
        val enabled = prefs.getString("enabled", "")!!.split(',').mapNotNull { n -> EngineId.entries.find { it.name == n } }.toSet()
        val engines = EngineId.entries.associateWith { id ->
            val k = id.name.lowercase()
            EngineVoice(
                voice = prefs.getString("$k.voice", null) ?: d.of(id).voice,
                voiceEn = prefs.getString("$k.voiceEn", null),
                speed = prefs.getFloat("$k.speed", 1f),
                pitch = prefs.getFloat("$k.pitch", 1f),
            )
        }
        return VoiceConfig(full, enabled, engines)
    }

    private fun save(c: VoiceConfig) {
        val e = prefs.edit()
            .putString("order", c.order.joinToString(",") { it.name })
            .putString("enabled", c.enabled.joinToString(",") { it.name })
        c.engines.forEach { (id, v) ->
            val k = id.name.lowercase()
            e.putString("$k.voice", v.voice).putString("$k.voiceEn", v.voiceEn).putFloat("$k.speed", v.speed).putFloat("$k.pitch", v.pitch)
        }
        e.apply()
    }
}
