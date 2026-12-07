package com.pawnai.assistant.llm

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Who answers what no local skill matched. Like the voices, the user orders and toggles them; the
 * first available one that does not decline answers. Local skills (clock, timer, phone…) always run
 * first and never leave the phone.
 */
enum class BackendId(val title: String, val blurb: String) {
    PAWN("Pawn server", "Your pawn agent: memory of this conversation, notes, sessions, tools. Needs the server."),
    LOCAL("Gemma on this phone", "On-device Gemma: routes to local skills or answers briefly. Works offline, ~3 s."),
    REMOTE("Server model", "pawn-server's small model picks a local skill for commands the phone didn't recognise. Fast; needs the server."),
}

data class BrainConfig(
    val order: List<BackendId> = listOf(BackendId.PAWN, BackendId.LOCAL),
    val enabled: Set<BackendId> = BackendId.entries.toSet(),
    /** Catalog id for pawn-server voice turns; empty = the server's voice model. */
    val pawnModel: String = "",
    /** Edge models (catalog ids); empty = the server's default. */
    val intentModel: String = "",
    val phraseModel: String = "",
    /** Whisper size on the server ("small", "medium"…); empty = the server's default. */
    val asrModel: String = "",
    /** Reword local skills' replies with the server's model (canonical text on any failure). */
    val phrase: Boolean = false,
    /** Transcribe with the server first (multi-language detection); the phone's recognizer is the fallback. */
    val remoteAsr: Boolean = false,
) {
    /** The backends to try, in priority order. */
    val chain: List<BackendId> get() = order.filter { it in enabled }
}

/** Brain preferences (SharedPreferences "brain"), observable by the setup screen. */
class BrainSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<BrainConfig> = _config.asStateFlow()
    val current: BrainConfig get() = _config.value

    fun update(f: (BrainConfig) -> BrainConfig) {
        val next = f(_config.value)
        _config.value = next
        save(next)
    }

    fun move(id: BackendId, delta: Int) = update { c ->
        val list = c.order.toMutableList()
        val i = list.indexOf(id)
        val j = (i + delta).coerceIn(0, list.lastIndex)
        if (i >= 0 && i != j) { list.removeAt(i); list.add(j, id) }
        c.copy(order = list)
    }

    fun setEnabled(id: BackendId, on: Boolean) = update { c -> c.copy(enabled = if (on) c.enabled + id else c.enabled - id) }
    fun setPawnModel(id: String) = update { c -> c.copy(pawnModel = id.trim()) }
    fun setIntentModel(id: String) = update { c -> c.copy(intentModel = id.trim()) }
    fun setPhraseModel(id: String) = update { c -> c.copy(phraseModel = id.trim()) }
    fun setAsrModel(id: String) = update { c -> c.copy(asrModel = id.trim()) }
    fun setPhrase(on: Boolean) = update { c -> c.copy(phrase = on) }
    fun setRemoteAsr(on: Boolean) = update { c -> c.copy(remoteAsr = on) }

    private fun load(): BrainConfig {
        val d = BrainConfig().let { c ->
            c.copy(
                pawnModel = prefs.getString(KEY_MODEL, "").orEmpty(),
                intentModel = prefs.getString("model.intent", "").orEmpty(),
                phraseModel = prefs.getString("model.phrase", "").orEmpty(),
                asrModel = prefs.getString("model.asr", "").orEmpty(),
                phrase = prefs.getBoolean("phrase", false),
                remoteAsr = prefs.getBoolean("asr.remote", false),
            )
        }
        // The server model is new: off until the user turns it on.
        if (!prefs.contains("order")) return d.copy(enabled = d.enabled - BackendId.REMOTE)
        val order = prefs.getString("order", "")!!.split(',').mapNotNull { n -> BackendId.entries.find { it.name == n } }
        val full = order + BackendId.entries.filter { it !in order } // new backends survive upgrades
        val enabled = prefs.getString("enabled", "")!!.split(',').mapNotNull { n -> BackendId.entries.find { it.name == n } }.toSet()
        return d.copy(order = full, enabled = enabled)
    }

    private fun save(c: BrainConfig) {
        prefs.edit()
            .putString("order", c.order.joinToString(",") { it.name })
            .putString("enabled", c.enabled.joinToString(",") { it.name })
            .putString(KEY_MODEL, c.pawnModel)
            .putString("model.intent", c.intentModel)
            .putString("model.phrase", c.phraseModel)
            .putString("model.asr", c.asrModel)
            .putBoolean("phrase", c.phrase)
            .putBoolean("asr.remote", c.remoteAsr)
            .apply()
    }

    companion object {
        const val PREFS = "brain"
        /** Read by [com.pawnai.assistant.settings.ServerSettings.model] too. */
        const val KEY_MODEL = "pawn.model"
    }
}
