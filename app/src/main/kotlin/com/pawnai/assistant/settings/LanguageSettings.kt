package com.pawnai.assistant.settings

import android.content.Context
import com.pawnai.assistant.brain.LanguageTracker
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the language screen shows: enabled languages (default first), the lock, and the live pick. */
data class LanguageState(val allowed: List<Lang>, val mode: String, val current: Lang)

/**
 * The user's languages (SharedPreferences "language") and the session's [LanguageTracker]. Voice
 * commands ("parla in inglese") change the lock through [LanguageControl]; the lock persists, the
 * sticky auto pick does not.
 */
class LanguageSettings(context: Context) : LanguageControl {
    private val prefs = context.applicationContext.getSharedPreferences("language", Context.MODE_PRIVATE)

    val tracker = LanguageTracker(
        allowed = prefs.getString(KEY_ALLOWED, null)?.split(',')?.mapNotNull { Lang.ofOrNull(it.ifBlank { null }) }?.distinct()
            ?: listOf(Lang.IT, Lang.EN),
        mode = prefs.getString(KEY_MODE, LanguageControl.AUTO) ?: LanguageControl.AUTO,
    )

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<LanguageState> = _state.asStateFlow()

    private fun snapshot() = LanguageState(tracker.allowed, tracker.mode, tracker.prior())
    private fun publish() {
        _state.value = snapshot()
        prefs.edit().putString(KEY_ALLOWED, tracker.allowed.joinToString(",") { it.code }).putString(KEY_MODE, tracker.mode).apply()
    }

    /** The language the next session or turn should start in. */
    fun prior(): Lang = tracker.prior()

    /** Record the language a turn was actually spoken in (sticky in auto mode). */
    fun commit(detected: Lang?, prob: Double = 1.0, short: Boolean = false, text: String? = null): Lang =
        tracker.commit(detected, prob, short, text).also { _state.value = snapshot() }

    override fun allowed(): List<Lang> = tracker.allowed
    override fun mode(): String = tracker.mode
    override fun setMode(mode: String): Boolean = tracker.setMode(mode).also { if (it) publish() }

    /** Enable or disable [lang]. The last language cannot be removed. */
    fun setAllowed(lang: Lang, on: Boolean) {
        val now = tracker.allowed
        tracker.allowed = if (on) (now + lang).distinct() else (now - lang).ifEmpty { now }
        publish()
    }

    /** Make [lang] the default (first) language, enabling it if needed. */
    fun setDefault(lang: Lang) {
        tracker.allowed = listOf(lang) + (tracker.allowed - lang)
        publish()
    }

    private companion object {
        const val KEY_ALLOWED = "allowed"
        const val KEY_MODE = "mode"
    }
}
