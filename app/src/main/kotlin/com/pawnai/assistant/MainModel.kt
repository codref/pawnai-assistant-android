package com.pawnai.assistant

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pawnai.assistant.handsfree.HandsFree
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.intent
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.ui.nav.Navigator
import com.pawnai.assistant.ui.pawn.DeckHost
import com.pawnai.assistant.ui.pawn.DeckState
import com.pawnai.assistant.ui.player.PlayerModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the main screen holds across rotations: where the user is, the deck's picks and the turns on
 * their way (leaving a page must not cancel a reply).
 */
class MainModel(application: Application) : AndroidViewModel(application) {
    val app = application.pawn
    val nav = Navigator()
    val console = ConsoleController(application, app.brain)
    val deck = DeckState()
    val player = PlayerModel(app, viewModelScope)

    private val prefs = application.getSharedPreferences("console", Context.MODE_PRIVATE)

    /** Deck: read typed replies out too (off = cards only). */
    var speakReplies by mutableStateOf(prefs.getBoolean(KEY_SPEAK_REPLIES, false))
        private set

    /** The phone's default assistant (checked whenever the app comes to the front). */
    var isAssistant by mutableStateOf(false)
    var newTake by mutableStateOf(false)
    /** Bumped by an intent asking for the Player page (the media notification's tap). */
    var openPlayer by mutableIntStateOf(0)
    /** The whole player is open over the page. */
    var nowPlaying by mutableStateOf(false)
    var serverTest by mutableStateOf("")

    /** The core swiped down to compact (false) or up to the stage (true); null = automatic. */
    var stageOverride by mutableStateOf<Boolean?>(null)

    init {
        HandsFree.enabled(application)
        HandsFree.loadStage(application)
        viewModelScope.launch { HandsFree.on.collect { stageOverride = null } }
    }

    fun speakReplies(on: Boolean) {
        speakReplies = on
        prefs.edit().putBoolean(KEY_SPEAK_REPLIES, on).apply()
    }

    val deckHost = object : DeckHost {
        override suspend fun submit(text: String, lang: Lang) {
            viewModelScope.async { console.submit(text, lang, speakReplies) }.await()
        }
        override suspend fun command(intent: String, slots: Map<String, Any>, shown: String, lang: Lang): Boolean =
            viewModelScope.async { console.command(intent, slots, shown, lang, speakReplies) }.await()
        override fun say(text: String, lang: Lang) = console.say(text, lang)
    }

    /** One of the Console's suggestions was tapped. */
    fun ask(text: String) { viewModelScope.launch { console.submit(text, app.language.prior(), speakReplies) } }

    fun saveServer(url: String, token: String?) {
        app.server.save(url, token)
        serverTest = "saved"
        viewModelScope.launch { app.serverHealth.check() }
    }

    /** One real conversation turn: proves URL, token and the agent all work. */
    fun testServer() {
        val s = app.server
        if (!s.configured) { serverTest = "no URL"; return }
        serverTest = "testing…"
        viewModelScope.launch {
            val t0 = System.nanoTime()
            serverTest = runCatching {
                withContext(Dispatchers.IO) {
                    PawnServerClient(s.url, s.token, 30_000).voice("voice:android-test", "Rispondi solo: ok", lang = "it")
                }
            }.fold(
                { "OK in ${(System.nanoTime() - t0) / 1_000_000} ms: \"${it.text.take(80)}\"" },
                { "failed: ${it.message}" },
            )
        }
    }

    override fun onCleared() = console.close()

    private companion object { const val KEY_SPEAK_REPLIES = "speak_replies" }
}
