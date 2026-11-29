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
}

data class BrainConfig(
    val order: List<BackendId> = listOf(BackendId.PAWN, BackendId.LOCAL),
    val enabled: Set<BackendId> = BackendId.entries.toSet(),
    /** Catalog id for pawn-server voice turns; empty = the server's voice model. */
    val pawnModel: String = "",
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

    private fun load(): BrainConfig {
        val d = BrainConfig()
        if (!prefs.contains("order")) return d.copy(pawnModel = prefs.getString(KEY_MODEL, "").orEmpty())
        val order = prefs.getString("order", "")!!.split(',').mapNotNull { n -> BackendId.entries.find { it.name == n } }
        val full = order + BackendId.entries.filter { it !in order } // new backends survive upgrades
        val enabled = prefs.getString("enabled", "")!!.split(',').mapNotNull { n -> BackendId.entries.find { it.name == n } }.toSet()
        return BrainConfig(full, enabled, prefs.getString(KEY_MODEL, "").orEmpty())
    }

    private fun save(c: BrainConfig) {
        prefs.edit()
            .putString("order", c.order.joinToString(",") { it.name })
            .putString("enabled", c.enabled.joinToString(",") { it.name })
            .putString(KEY_MODEL, c.pawnModel)
            .apply()
    }

    companion object {
        const val PREFS = "brain"
        /** Read by [com.pawnai.assistant.settings.ServerSettings.model] too. */
        const val KEY_MODEL = "pawn.model"
    }
}
