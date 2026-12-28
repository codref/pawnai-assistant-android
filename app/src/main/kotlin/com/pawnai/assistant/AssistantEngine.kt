package com.pawnai.assistant

import android.content.Context
import android.util.Log
import com.pawnai.assistant.brain.ReplyBackend
import com.pawnai.assistant.brain.Route
import com.pawnai.assistant.brain.Router
import com.pawnai.assistant.brain.SelectorBackend
import com.pawnai.assistant.brain.SkillBackend
import com.pawnai.assistant.brain.Turn
import com.pawnai.assistant.brain.TurnLog
import com.pawnai.assistant.bridge.AndroidPhoneBridgeControl
import com.pawnai.assistant.edge.EdgeRole
import com.pawnai.assistant.handsfree.AndroidHandsFreeControl
import com.pawnai.assistant.llm.BackendId
import com.pawnai.assistant.llm.EdgeHub
import com.pawnai.assistant.llm.GemmaToolSelector
import com.pawnai.assistant.sdk.AmbientControl
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.ConversationHandOff
import com.pawnai.assistant.sdk.HandsFreeControl
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.PhoneBridgeControl
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.RecorderControl
import com.pawnai.assistant.sdk.SensorControl
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.skills.calls.CallDesk
import com.pawnai.assistant.skills.calls.CallsSkill
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.core.CoreSkill
import com.pawnai.assistant.skills.handsfree.HandsFreeSkill
import com.pawnai.assistant.skills.language.LanguageSkill
import com.pawnai.assistant.skills.media.MediaSkill
import com.pawnai.assistant.skills.pawn.Listening
import com.pawnai.assistant.skills.pawn.NoteSkill
import com.pawnai.assistant.skills.pawn.PawnAccess
import com.pawnai.assistant.skills.pawn.PawnServerSettings
import com.pawnai.assistant.skills.pawn.PawnSkill
import com.pawnai.assistant.skills.phone.PhoneSkill
import com.pawnai.assistant.skills.places.PlacesSkill
import com.pawnai.assistant.skills.radio.RadioSkill
import com.pawnai.assistant.skills.recording.RecordingSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import java.io.File
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val app = context.pawn
    val server = app.server
    private val services = Services.of(
        PawnServerSettings::class to server,
        TimerService::class to app.timers,
        HandsFreeControl::class to AndroidHandsFreeControl(app),
        PhoneBridgeControl::class to AndroidPhoneBridgeControl(app),
        PawnAccess::class to app.access,
        LanguageControl::class to app.language,
        PlaybackControl::class to app.playback,
        RecorderControl::class to app.recorder,
        AmbientControl::class to app.ambient,
        SensorControl::class to app.sensors,
        MediaLibrary::class to app.library,
        CallDesk::class to app.alerts,
        // "metti l'articolo sulle zebre" with nothing in the library: pawn-server's conversation searches.
        ConversationHandOff::class to ConversationHandOff { utterance, ctx ->
            if (BackendId.PAWN in brainSettings.current.chain && pawn.unavailable(ctx) == null) pawn.tryConverse(utterance, ctx) else null
        },
    )
    val pawn = PawnSkill()
    val registry = SkillRegistry(
        listOf(
            CoreSkill(), ClockSkill(), TimerSkill(),
            HandsFreeSkill(),
            PhoneSkill(),
            pawn,
            NoteSkill(),
            LanguageSkill(),
            // Library before radio: "my music" / "collection …" are the library's, stations the radio's.
            MediaSkill(app.playback),
            RadioSkill(app.playbackSettings, playback = app.playback),
            RecordingSkill(app.recorder, app.ambient),
            PlacesSkill(app.sensors),
            CallsSkill(),
        ),
    )
    val llm: GemmaToolSelector? = GemmaToolSelector.modelFile(app).takeIf { it.exists() }
        ?.let { GemmaToolSelector(app, it, registry) }
    private val brainSettings = app.pawn.brainSettings
    /** pawn-server's edge models: intent parsing, phrasing, speech recognition. */
    val edge = EdgeHub(server, brainSettings)
    private val remoteBackend: ReplyBackend = SelectorBackend(BackendId.REMOTE.name.lowercase(), edge.selector, quick = true) {
        edge.gate.unavailable(EdgeRole.LLM)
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
        BackendId.REMOTE -> edge.gate.unavailable(EdgeRole.LLM)
    }
    private val mutex = Mutex()
    /** What the fast path missed, and why, for the intent test set. Stays on the phone. */
    private val turnLog = TurnLog(File(app.getExternalFilesDir("logs"), "intent.jsonl"))

    private val _turns = MutableStateFlow<List<TurnEntry>>(emptyList())
    val turns: StateFlow<List<TurnEntry>> = _turns

    val floorHolder: String? get() = router.floorHolder
    val floorListenMs: Long get() = router.floorListenMs
    /** Pawn is taking in a story ("ti racconto una cosa"): it listens and says nothing. */
    val telling: Boolean get() = pawn.listening == Listening.TAKING_IN
    /** What was told so far and not sent yet. */
    val told: String get() = pawn.story

    /** Nobody spoke for as long as the floor was held. Null = the floor holder has nothing to say about it. */
    suspend fun silence(lang: Lang): Turn? = mutex.withLock {
        router.chain = chain()
        router.silence(context(lang) {})?.also { logTurn("", lang, it) }
    }?.also(::pullServerCommands)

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
        router.hold("pawn", PawnSkill.FOLLOW_UP_MS)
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

    /** [typed]: from the console. Nobody pauses between typed lines, so a typed story is sent as it is. */
    suspend fun handle(utterance: String, lang: Lang, typed: Boolean = false, announce: (String) -> Unit = {}): Turn =
        mutex.withLock {
            app.access.touch() // any use of the assistant pushes full access's idle expiry back
            router.chain = chain()
            var turn = router.handle(utterance, context(lang, announce))
            logTurn(utterance, lang, turn)
            while (typed && pawn.holdsStory) turn = router.silence(context(lang, announce)) ?: break
            phrased(turn, utterance, lang)
        }.also(::pullServerCommands)

    private fun logTurn(utterance: String, lang: Lang, turn: Turn) {
        val at = System.currentTimeMillis()
        app.scope.launch(Dispatchers.IO) {
            runCatching { turnLog.add(utterance, lang, turn, at) }
                .onFailure { Log.w("PawnBrain", "intent log: ${it.message}") }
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
        app.scope.launch(Dispatchers.IO) {
            runCatching { app.bridge.drainCommands() }
                .onSuccess { if (it > 0) Log.i("PawnLink", "after turn: ran $it command(s) the server queued") }
                .onFailure { Log.d("PawnLink", "after turn: ${it.message}") }
            app.alerts.sync() // "ricordami…" may just have been said
        }
    }

    /**
     * A local skill's plain reply, reworded by the server's model when phrasing is on (the canonical
     * text when it is off, unreachable, slow, or changes a fact). Never server answers or verbatim intents.
     */
    private suspend fun phrased(turn: Turn, utterance: String, lang: Lang): Turn {
        if (!brainSettings.current.phrase) return turn
        val call = turn.invocation ?: return turn
        val text = (turn.result.speech as? Speech.Text)?.text ?: return turn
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
        val said = (turn.result.speech as? Speech.Text)?.text.orEmpty()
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
private val SERVER_SKILLS = setOf("pawn", "media", "note")
