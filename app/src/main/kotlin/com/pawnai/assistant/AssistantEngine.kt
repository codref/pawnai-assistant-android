package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.brain.ReplyBackend
import com.pawnai.assistant.brain.Route
import com.pawnai.assistant.brain.Router
import com.pawnai.assistant.brain.SelectorBackend
import com.pawnai.assistant.brain.SkillBackend
import com.pawnai.assistant.llm.BackendId
import com.pawnai.assistant.brain.Turn
import com.pawnai.assistant.llm.GemmaToolSelector
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.core.CoreSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock

data class TurnEntry(
    val utterance: String,
    val route: Route,
    val skillId: String?,
    val intentId: String?,
    val reply: String,
    val card: Card?,
    val millis: Long,
    val voice: Boolean = false,
    val atMillis: Long = System.currentTimeMillis(),
)

/**
 * Process-wide assistant brain: skills, router (fast path → the user's reply chain: pawn-server and/or
 * Gemma, Settings → Brain) and the turn log.
 * Shared by the text console and the voice session; speech output is the caller's job.
 */
class AssistantBrain(context: Context) {
    private val app = context.applicationContext as PawnApp
    val server = com.pawnai.assistant.settings.ServerSettings(app)
    private val services = Services.of(
        com.pawnai.assistant.skills.pawn.PawnServerSettings::class to server,
        TimerService::class to app.timers,
        com.pawnai.assistant.sdk.HandsFreeControl::class to com.pawnai.assistant.handsfree.AndroidHandsFreeControl(app),
        com.pawnai.assistant.sdk.PhoneBridgeControl::class to com.pawnai.assistant.bridge.AndroidPhoneBridgeControl(app),
        com.pawnai.assistant.skills.pawn.PawnAccess::class to app.access,
        com.pawnai.assistant.sdk.LanguageControl::class to app.language,
        com.pawnai.assistant.sdk.PlaybackControl::class to app.playback,
        com.pawnai.assistant.sdk.RecorderControl::class to app.recorder,
        com.pawnai.assistant.sdk.AmbientControl::class to app.ambient,
        com.pawnai.assistant.sdk.SensorControl::class to app.sensors,
        com.pawnai.assistant.sdk.MediaLibrary::class to com.pawnai.assistant.playback.AndroidMediaLibrary(app),
        // "metti l'articolo sulle zebre" with nothing in the library: pawn-server's conversation searches.
        com.pawnai.assistant.sdk.ConversationHandOff::class to com.pawnai.assistant.sdk.ConversationHandOff { utterance, ctx ->
            if (BackendId.PAWN in brainSettings.current.chain && pawn.unavailable(ctx) == null) pawn.tryConverse(utterance, ctx) else null
        },
    )
    val pawn = com.pawnai.assistant.skills.pawn.PawnSkill()
    val registry = SkillRegistry(
        listOf(
            CoreSkill(), ClockSkill(), TimerSkill(),
            com.pawnai.assistant.skills.handsfree.HandsFreeSkill(),
            com.pawnai.assistant.skills.phone.PhoneSkill(),
            pawn,
            com.pawnai.assistant.skills.pawn.NoteSkill(),
            com.pawnai.assistant.skills.language.LanguageSkill(),
            // Library before radio: "my music" / "collection …" are the library's, stations the radio's.
            com.pawnai.assistant.skills.media.MediaSkill(app.playback),
            com.pawnai.assistant.skills.radio.RadioSkill(app.playbackSettings, playback = app.playback),
            com.pawnai.assistant.skills.recording.RecordingSkill(app.recorder, app.ambient),
            com.pawnai.assistant.skills.places.PlacesSkill(app.sensors),
        ),
    )
    val llm: GemmaToolSelector? = GemmaToolSelector.modelFile(app).takeIf { it.exists() }
        ?.let { GemmaToolSelector(app, it, registry) }
    private val brainSettings = (app as PawnApp).brainSettings
    /** pawn-server's edge models: intent parsing, phrasing, speech recognition. */
    val edge = com.pawnai.assistant.llm.EdgeHub(server, brainSettings)
    private val remoteBackend: ReplyBackend = SelectorBackend(BackendId.REMOTE.name.lowercase(), edge.selector, quick = true) {
        edge.gate.unavailable(com.pawnai.assistant.edge.EdgeRole.LLM)
    }
    private val localBackend: ReplyBackend? = llm?.let { SelectorBackend(BackendId.LOCAL.name.lowercase(), it) }
    private val pawnBackend: ReplyBackend = SkillBackend(BackendId.PAWN.name.lowercase(), "pawn") { ctx -> pawn.unavailable(ctx) }
    private val router = Router(registry).apply { remoteSkills = setOf("pawn") }

    /** The reply chain in the user's order (a missing Gemma model simply drops out). */
    fun chain(): List<ReplyBackend> = brainSettings.current.chain.mapNotNull {
        when (it) {
            BackendId.PAWN -> pawnBackend
            BackendId.LOCAL -> localBackend
            BackendId.REMOTE -> remoteBackend
        }
    }

    /** Why [id] can't answer right now, or null (for the Brain screen; cheap). */
    fun unavailable(id: BackendId): String? = when (id) {
        BackendId.PAWN -> pawn.unavailable(context(Lang.IT) {})
        BackendId.LOCAL -> if (llm == null) "model not installed (${GemmaToolSelector.MODEL_FILE})" else null
        BackendId.REMOTE -> edge.gate.unavailable(com.pawnai.assistant.edge.EdgeRole.LLM)
    }
    private val mutex = Mutex()
    /** What the fast path missed, and why, for the intent test set. Stays on the phone. */
    private val turnLog = com.pawnai.assistant.brain.TurnLog(java.io.File(app.getExternalFilesDir("logs"), "intent.jsonl"))

    private val _turns = MutableStateFlow<List<TurnEntry>>(emptyList())
    val turns: StateFlow<List<TurnEntry>> = _turns

    val floorHolder: String? get() = router.floorHolder
    val floorListenMs: Long get() = router.floorListenMs
    /** Nobody spoke in the follow-up window: the floor closes; full access stays until idle; the pawn session rolls on. */
    fun floorTimedOut() {
        if (router.floorHolder == "pawn") pawn.release()
        router.floorTimedOut()
    }

    /**
     * Headphones session: continue the rolling pawn-server conversation, holding the floor from the first
     * word (no "parliamo", no Gemma detour). Local commands still run locally. False = no server.
     */
    suspend fun beginConversation(): Boolean = mutex.withLock {
        if (!server.configured) return@withLock false
        pawn.release()
        router.hold("pawn", com.pawnai.assistant.skills.pawn.PawnSkill.FOLLOW_UP_MS)
        true
    }

    /**
     * A `/command`: run [intentId] directly (no matching, no reply chain). Null = no such intent.
     * Replies of `pawn.*` commands are not reworded (see [phrased]).
     */
    suspend fun command(intentId: String, slots: Map<String, Any>, utterance: String, lang: Lang, announce: (String) -> Unit = {}): Turn? =
        mutex.withLock {
            app.access.touch()
            router.command(intentId, slots, utterance, context(lang, announce))?.let { phrased(it, utterance, lang) }
        }?.also(::pullServerCommands)

    /** Close the session's conversation: the next session asks the server again (resume or roll over). */
    suspend fun endConversation() = mutex.withLock {
        pawn.release()
        router.floorTimedOut()
    }

    fun context(lang: Lang, announce: (String) -> Unit) = object : SkillContext {
        override val lang = lang
        override val clock: Clock = Clock.systemDefaultZone()
        override val services = this@AssistantBrain.services
        override fun skills() = registry.manifests()
        override fun announce(text: String) = announce(text)
    }

    /** The language to speak [turn]'s reply in: a language switch answers in the new language. */
    fun replyLang(turn: Turn, lang: Lang): Lang =
        if (turn.invocation?.intentId == LANGUAGE_SET) app.language.prior() else lang

    suspend fun handle(utterance: String, lang: Lang, announce: (String) -> Unit = {}): Turn =
        mutex.withLock {
            app.access.touch() // any use of the assistant pushes full access's idle expiry back
            router.chain = chain()
            val turn = router.handle(utterance, context(lang, announce))
            logTurn(utterance, lang, turn)
            phrased(turn, utterance, lang)
        }.also(::pullServerCommands)

    private fun logTurn(utterance: String, lang: Lang, turn: Turn) {
        val at = System.currentTimeMillis()
        app.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { turnLog.add(utterance, lang, turn, at) }
                .onFailure { android.util.Log.w("PawnBrain", "intent log: ${it.message}") }
        }
    }

    /**
     * Pawn's tools queue commands for this phone (`media_play`, `media_control`, …) without waiting,
     * and wake it with a UnifiedPush message. The push is not reliable (the distributor gets killed by
     * battery savers), so after a turn the server answered, fetch whatever it queued ourselves.
     */
    private fun pullServerCommands(turn: Turn) {
        val server = turn.route == Route.FLOOR_CONVERSE || turn.skillId in SERVER_SKILLS
        if (!server) return
        app.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { app.bridge.drainCommands() }
                .onSuccess { if (it > 0) android.util.Log.i("PawnLink", "after turn: ran $it command(s) the server queued") }
                .onFailure { android.util.Log.d("PawnLink", "after turn: ${it.message}") }
        }
    }

    /**
     * A local skill's plain reply, reworded by the server's model when phrasing is on (the canonical
     * text when it is off, unreachable, slow, or changes a fact). Never server answers or verbatim intents.
     */
    private suspend fun phrased(turn: Turn, utterance: String, lang: Lang): Turn {
        if (!brainSettings.current.phrase) return turn
        val call = turn.invocation ?: return turn
        val text = (turn.result.speech as? com.pawnai.assistant.sdk.Speech.Text)?.text ?: return turn
        if (call.skillId in setOf("pawn")) return turn
        val spec = registry.skill(call.skillId)?.intents?.firstOrNull { it.id == call.intentId } ?: return turn
        if (!spec.phrase) return turn
        val speech = edge.phraser.phrase(call.intentId, utterance, text, lang, edge.scope)
        return turn.copy(result = turn.result.copy(speech = speech))
    }

    /**
     * Brain screen test: route [text] like a spoken turn and describe who answered. The floor is
     * dropped afterwards so a test never leaves a conversation listening.
     */
    suspend fun probe(text: String, lang: Lang): String = mutex.withLock {
        router.chain = chain()
        val t0 = System.nanoTime()
        val turn = router.handle(text, context(lang) {})
        val ms = (System.nanoTime() - t0) / 1_000_000
        router.floorTimedOut()
        val said = (turn.result.speech as? com.pawnai.assistant.sdk.Speech.Text)?.text.orEmpty()
        buildString {
            append(turn.backend ?: turn.skillId ?: "-").append(" · ").append(turn.route.name.lowercase()).append(" · ").append(ms).append(" ms")
            if (turn.localFirst.isNotEmpty()) append("\nlocal first: ").append(turn.localFirst.joinToString("; "))
            if (turn.skipped.isNotEmpty()) append("\nskipped: ").append(turn.skipped.joinToString("; "))
            if (said.isNotBlank()) append("\n“").append(said).append("”")
        }
    }

    fun record(entry: TurnEntry) = _turns.update { it + entry }
}

private const val LANGUAGE_SET = "language.set"

/** Skills whose answers can come from Pawn's agent (which may queue commands for this phone). */
private val SERVER_SKILLS = setOf("pawn", "media")
