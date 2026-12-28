package com.pawnai.assistant.skills.pawn

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.CircuitBreaker
import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.Text
import com.pawnai.assistant.sdk.intent
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Spoken conversation with the pawn agent (pawn-server). "Parliamo" opens a conversation: the skill
 * holds the floor, so every utterance goes to the server and the assistant keeps listening after
 * each answer (no wake word) until silence, "fine conversazione" or "stop". It is also the router's
 * fallback: anything no local skill or tool handles becomes a turn of the conversation.
 *
 * Access starts as "chat" (no server-side tools). "Sblocca le sessioni" asks the phone to verify the
 * user (fingerprint, face or screen lock, see [PawnAccess]); while unlocked, turns go out as "full".
 * Access locks again on "blocca le sessioni", when the server sends the lock control, on "nuova
 * conversazione" / "continua qui", or after a stretch without use. Releasing the floor (silence,
 * "fine conversazione", the end of a headset session) does not lock it. "Sblocca col telefono" (said to the laptop in the
 * Linux client) means the same thing here: this is the phone.
 *
 * The conversation is a rolling session per device (`POST /v1/pawn/voice/session`): ending, timing
 * out or the server's `end` control only release the floor, and the next wake continues the same
 * conversation until the server rolls it over (idle hours) or the user says "nuova conversazione".
 * Unregistered phones keep a local `voice:<uuid>` the same way.
 *
 * "Ti racconto una cosa" is listen mode ([Listening]): the skill only takes in what is said, however
 * long and with whatever pauses. A longer pause asks "È tutto?"; yes, or no answer, sends everything as
 * one turn; "no", or simply going on, keeps listening; "lascia perdere" drops it.
 *
 * Quick drops ("nota: …") are [NoteSkill]: same server, but never a conversation turn.
 *
 * As a reply-chain backend ([tryConverse]) an unreachable server answers null and trips a circuit
 * breaker, so the next backend (the phone's LLM) answers instead of waiting on a timeout again.
 *
 * "Continua qui" takes over the conversation the laptop (or another assistant) was having in the last
 * few minutes (pawn-server `/v1/pawn/voice/active` + `claim`, pawnai docs/VOICE_PROTOCOL.md). Turns
 * carry this phone's device id once the phone bridge is registered.
 */
class PawnSkill(
    private val clientFactory: (PawnServerSettings) -> PawnServerClient = { PawnServerClient(it.url, it.token) },
    private val newId: () -> String = { "voice:" + UUID.randomUUID() },
) : Skill {
    override val manifest = SkillManifest(
        id = "pawn",
        name = mapOf(Lang.IT to "Pawn", Lang.EN to "Pawn"),
        summary = mapOf(Lang.IT to "parlare con l'agente pawn", Lang.EN to "talk with the pawn agent"),
    )

    var conversation: String? = null
        private set(v) { field = v; publish() }
    /** True after a release: ask the server again on the next turn (resume or roll over). */
    private var stale = true
        set(v) { field = v; publish() }
    private var failures = 0
    /** The model the server reported for this session (for the Brain screen). */
    var serverModel: String? = null
        private set(v) { field = v; publish() }

    private val _info = MutableStateFlow(PawnSessionInfo())
    /** The conversation as the Pawn deck's session bar shows it. */
    val info: StateFlow<PawnSessionInfo> = _info.asStateFlow()
    private fun publish() { _info.value = PawnSessionInfo(conversation, serverModel, conversation != null && !stale, listening) }

    /** Listen mode, and what was told so far. */
    var listening: Listening = Listening.OFF
        private set(v) { field = v; publish() }
    private val told = mutableListOf<String>()
    /** Something was told and not sent yet. */
    val holdsStory: Boolean get() = listening != Listening.OFF && told.isNotEmpty()
    val story: String get() = told.joinToString(" ") { it.trim() }.trim()
    val breaker = CircuitBreaker()
    /** The last answer's screen-only detail (markdown), for "leggimelo tutto". */
    var lastDisplay: String? = null
        private set

    /** Why pawn-server can't take a turn right now (cheap: no network), or null. */
    fun unavailable(ctx: SkillContext): String? {
        val s = settings(ctx) ?: return "no server configured"
        return breaker.open(s.url)
    }

    override val intents = listOf(
        intent("pawn.listen") {
            phrase = false
            description = "The user wants to tell pawn something long without being interrupted"
            exposeToLlm = false
            slot("content", SlotType.FreeText(MAX_CONTENT), "What was already told, in the same breath", required = false)
            phrases(
                Lang.IT, "ti racconto una cosa", "ti devo (dire|raccontare) una cosa", "ascoltami", "stammi a sentire",
                "fammi (parlare|spiegare|raccontare)",
            )
            phrases(Lang.EN, "let me (tell you [something]|explain|talk)", "listen to me", "hear me out")
        },
        intent("pawn.start") {
            phrase = false
            description = "Start a spoken conversation with the pawn agent"
            exposeToLlm = false
            slot("content", SlotType.FreeText(MAX_CONTENT), "What was already said, in the same breath", required = false)
            phrases(
                Lang.IT, "parliamo [un po]", "chiacchieriamo", "voglio parlare [con te|con pawn]",
                "(inizia|iniziamo|avvia|apri|facciamo|cominciamo) [una|la] (conversazione|chiacchierata)",
            )
            phrases(Lang.EN, "let s (talk|chat)", "(start|begin|open|have) [a|the] (conversation|chat)", "i want to talk [to you]")
        },
        intent("pawn.end") {
            phrase = false
            description = "End the conversation with the pawn agent"
            exposeToLlm = false
            phrases(
                Lang.IT, "(fine|chiudi|chiudiamo|termina|finiamo|basta) [la|con la] (conversazione|chiacchierata)",
                "abbiamo finito", "ho finito", "ciao ciao", "a dopo", "arrivederci",
            )
            phrases(Lang.EN, "(end|close|stop|finish) [the] (conversation|chat)", "we re done", "that s all", "goodbye", "bye")
        },
        intent("pawn.unlock") {
            phrase = false
            description = "Unlock full access (sessions, notes, tools) of the pawn agent"
            exposeToLlm = false
            phrases(
                Lang.IT, "sblocca [le|la|i|gli] [sessioni|sessione|accesso [completo]|strumenti|tutto]",
                "(attiva|dammi|voglio) [l] accesso completo",
            )
            phrases(Lang.EN, "unlock [the] [sessions|session|full access|access|tools]", "(give me|enable) full access")
        },
        intent("pawn.lock") {
            phrase = false
            description = "Lock the pawn agent back to chat only"
            exposeToLlm = false
            phrases(
                Lang.IT, "(blocca|richiudi|riblocca|revoca|togli) [le|la|i|gli|l] (sessioni|sessione|accesso [completo]|strumenti|pawn|tutto)",
                "(blocca|richiudi) [l] accesso",
            )
            phrases(Lang.EN, "lock [the] (sessions|session|full access|access|tools|pawn)", "revoke [full] access")
        },
        intent("pawn.unlock_phone") {
            phrase = false
            description = "Unlock full access by confirming on the phone"
            exposeToLlm = false
            phrases(Lang.IT, "sblocca (col|con il|dal|sul) telefono", "sblocca (col|con il|dal) cellulare")
            phrases(Lang.EN, "unlock (with|from|on) [the|my] phone")
        },
        intent("pawn.resume") {
            phrase = false
            description = "Continue here the conversation started on another device"
            exposeToLlm = false
            phrases(
                Lang.IT, "(continua|continuiamo|riprendi|riprendiamo|prosegui|proseguiamo) (qui|qua|la conversazione|il discorso|da qui)",
            )
            phrases(Lang.EN, "(continue|resume) (here|the conversation)", "pick up where we left off")
        },
        intent("pawn.new") {
            phrase = false
            description = "Start a new conversation with the pawn agent, forgetting the current one"
            exposeToLlm = false
            phrases(
                Lang.IT, "(nuova|una nuova|un altra) (conversazione|chiacchierata)", "ricominciamo [da capo]",
                "(cambiamo|cambia) (argomento|discorso)", "dimentica [tutto] [quello che ci siamo detti]",
            )
            phrases(Lang.EN, "[a] new (conversation|chat)", "start over", "(change|new) [the] subject", "forget [about] [it|that|everything]")
        },
        intent("pawn.read") {
            phrase = false
            description = "Read aloud the details pawn showed on the screen"
            exposeToLlm = false
            phrases(
                Lang.IT, "(leggi|leggimi|leggimelo|leggilo|leggici) [tutto|il resto|lo schermo|i dettagli|quello sullo schermo]",
            )
            phrases(Lang.EN, "read [me|it|us] [all|it all|the rest|the screen|the details|out|it out]")
        },
        intent("pawn.ask") {
            phrase = false
            description = "Ask the pawn agent a question (general knowledge, the user's notes and data)"
            slot("question", SlotType.FreeText(300), "The question, in the user's words")
            phrases(Lang.IT, "chiedi a pawn {question}", "domanda a pawn {question}")
            phrases(Lang.EN, "ask pawn {question}")
        },
    )

    /**
     * Release the conversation: the next turn asks the server again, which resumes the same session
     * while it is recent. Nothing is forgotten, and full access stays as it is (it expires when idle).
     */
    fun release() { stale = true; failures = 0; forgetStory() }

    private fun forgetStory() { told.clear(); listening = Listening.OFF }
    /** Kept for callers of the old API: a release (the session is rolling now). */
    fun reset() = release()

    private fun access(ctx: SkillContext) = ctx.services.get<PawnAccess>()

    private fun settings(ctx: SkillContext) = ctx.services.get<PawnServerSettings>()?.takeIf { it.configured }

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val it = ctx.lang == Lang.IT
        return when (call.intentId) {
            "pawn.start" -> {
                if (settings(ctx) == null) return notConfigured(ctx)
                failures = 0
                call.slot<String>("content")?.let { said -> return converse(said, ctx) }
                SkillResult(Speech.Text(if (it) "Dimmi." else "I'm listening."), floor = Floor.Hold(FOLLOW_UP_MS))
            }
            "pawn.listen" -> {
                if (settings(ctx) == null) return notConfigured(ctx)
                failures = 0
                told.clear()
                call.slot<String>("content")?.let { said -> told += said } // the story began with the phrase
                keepListening(if (it) "Ti ascolto." else "I'm listening.")
            }
            "pawn.new" -> startNew(ctx)
            "pawn.end" -> {
                val was = conversation != null && !stale
                release()
                SkillResult(
                    Speech.Text(if (!was) (if (it) "Non stiamo parlando." else "We're not talking.") else if (it) "Ok, a dopo." else "Okay, talk later."),
                    floor = Floor.Release, endSession = was,
                )
            }
            "pawn.resume" -> resume(ctx)
            "pawn.unlock", "pawn.unlock_phone" -> {
                if (settings(ctx) == null) return notConfigured(ctx)
                val a = access(ctx) ?: return SkillResult.say(if (it) "Lo sblocco non è disponibile qui." else "Unlocking isn't available here.")
                failures = 0 // unlocking implies talking
                if (a.unlocked) return SkillResult(Speech.Text(if (it) "È già sbloccato." else "It's already unlocked."), floor = Floor.Hold(FOLLOW_UP_MS))
                a.requestUnlock()
                // Give the user time to reach the phone; the app announces the result.
                SkillResult(Speech.Text(if (it) "Conferma sul telefono." else "Confirm on the phone."), floor = Floor.Hold(UNLOCK_WAIT_MS))
            }
            "pawn.lock" -> {
                val a = access(ctx)
                if (a == null || !a.unlocked) return SkillResult(Speech.Text(if (it) "È già bloccato." else "It's already locked."), floor = Floor.Keep)
                a.lock()
                SkillResult(Speech.Text(if (it) "Accesso completo bloccato." else "Full access locked."), floor = Floor.Keep)
            }
            "pawn.ask" -> converse(call.require("question"), ctx)
            "pawn.read" -> read(ctx)
            else -> SkillResult.Silent
        }
    }

    // ---- listen mode: text below is normalised (lowercase, no accents: "è" → "e")

    override fun fastMatch(text: String, lang: Lang): FastMatch? =
        FastMatch("pawn.listen").takeIf { listening == Listening.OFF && words(text) <= MAX_START_WORDS && LISTEN.containsMatchIn(text) && !ALWAYS.containsMatchIn(text) }

    override fun opener(text: String, utterance: String, lang: Lang): FastMatch? = when {
        LISTEN_OPENS.containsMatchIn(text) -> FastMatch("pawn.listen", mapOf("content" to utterance))
        START_OPENS.containsMatchIn(text) -> FastMatch("pawn.start", mapOf("content" to utterance))
        else -> null
    }

    private fun keepListening(say: String? = null): SkillResult {
        listening = Listening.TAKING_IN
        return SkillResult(say?.let { Speech.Text(it) }, floor = Floor.Hold(LISTEN_PAUSE_MS))
    }

    override suspend fun take(utterance: String, ctx: SkillContext): SkillResult? {
        val it = ctx.lang.canonical == Lang.IT
        val text = Text.stripFillers(Text.normalize(utterance), ctx.lang)
        val short = words(text) <= MAX_ANSWER_WORDS
        if (listening == Listening.OFF) return null
        if (short && DROP.containsMatchIn(text)) {
            forgetStory()
            return SkillResult(Speech.Text(if (it) "Ok, lascio perdere." else "Okay, forget it."), floor = Floor.Hold(FOLLOW_UP_MS))
        }
        if (listening == Listening.TAKING_IN) {
            if (short && DONE.containsMatchIn(text)) return sendStory(ctx)
            told += utterance
            return keepListening()
        }
        // "È tutto?" is open. The answer is judged on how it starts; the rest of it is more of the story.
        YES.find(text)?.let { m -> rest(m)?.let { r -> told += r }; return sendStory(ctx) }
        MORE.find(text)?.let { m ->
            val rest = rest(m)?.also { r -> told += r }
            return keepListening(if (rest != null) null else if (it) "Ok, continua." else "Okay, go on.")
        }
        return null // maybe a command ("che ore sono"); if not, it comes back through tryConverse
    }

    private fun rest(m: MatchResult): String? = m.groups["rest"]?.value?.trim()?.takeIf { r -> words(r) >= 2 }

    override suspend fun silence(ctx: SkillContext): SkillResult? = when {
        !holdsStory -> { forgetStory(); null } // "ti racconto…" and then nothing
        listening == Listening.TAKING_IN -> {
            listening = Listening.ASKING
            SkillResult(Speech.Text(if (ctx.lang.canonical == Lang.IT) "È tutto?" else "Is that all?"), floor = Floor.Hold(LISTEN_ANSWER_MS))
        }
        else -> sendStory(ctx)
    }

    /** Everything told, as one turn. An unanswered story says so ([converse]), never nothing. */
    suspend fun sendStory(ctx: SkillContext): SkillResult {
        val text = story
        forgetStory()
        if (text.isEmpty()) {
            return SkillResult(Speech.Text(if (ctx.lang.canonical == Lang.IT) "Non ho niente da mandare." else "There's nothing to send."), floor = Floor.Hold(FOLLOW_UP_MS))
        }
        return converse(text, ctx)
    }

    private fun words(text: String) = if (text.isBlank()) 0 else text.split(' ').size

    /** "Leggimelo tutto": speak the last answer's screen detail; the conversation stays open. */
    private fun read(ctx: SkillContext): SkillResult {
        val it = ctx.lang == Lang.IT
        val text = lastDisplay?.let { d -> Text.speakable(d) }.orEmpty()
        if (text.isBlank()) {
            return SkillResult(Speech.Text(if (it) "Non c'è altro da leggere." else "There's nothing more to read."), floor = Floor.Keep)
        }
        val holding = conversation != null && !stale
        return SkillResult(Speech.Text(text), floor = if (holding) Floor.Hold(FOLLOW_UP_MS) else Floor.Keep)
    }

    /** The conversation key for the next turn: the device's rolling session, asked again after a release. */
    private suspend fun ensureConversation(s: PawnServerSettings, ctx: SkillContext): String {
        val current = conversation
        if (current != null && !stale) return current
        val device = s.deviceId.ifBlank { null }
        val key = if (device == null) current ?: newId() else try {
            withContext(Dispatchers.IO) { clientFactory(s).session(device, ctx.lang.code) }
                .also { serverModel = it.model }.conversation
        } catch (e: PawnServerException) {
            current ?: newId() // the voice turn will report the server problem
        }
        conversation = key; stale = false
        return key
    }

    /** "Nuova conversazione": end the session on the server and open a fresh one. */
    private suspend fun startNew(ctx: SkillContext): SkillResult {
        val s = settings(ctx) ?: return notConfigured(ctx)
        val it = ctx.lang == Lang.IT
        val device = s.deviceId.ifBlank { null }
        val fresh = if (device == null) null else try {
            withContext(Dispatchers.IO) { clientFactory(s).session(device, ctx.lang.code, new = true) }
        } catch (e: PawnServerException) { null }
        access(ctx)?.lock()
        conversation = fresh?.conversation ?: newId(); stale = false; failures = 0
        lastDisplay = null
        fresh?.model?.let { m -> serverModel = m }
        return SkillResult(
            Speech.Text(if (it) "Ok, nuova conversazione." else "Okay, new conversation."),
            floor = Floor.Hold(FOLLOW_UP_MS),
        )
    }

    override suspend fun converse(text: String, ctx: SkillContext): SkillResult {
        settings(ctx) ?: return notConfigured(ctx)
        tryConverse(text, ctx)?.let { return it }
        val it = ctx.lang == Lang.IT
        if (failures >= MAX_FAILURES) {
            release()
            return SkillResult(
                Speech.Text(if (it) "Pawn non risponde. Chiudo la conversazione." else "Pawn isn't answering. Closing the conversation."),
                floor = Floor.Release, endSession = true,
            )
        }
        return SkillResult(
            Speech.Text(if (it) "Non riesco a raggiungere pawn, riprova." else "I can't reach pawn, try again."),
            floor = Floor.Hold(FOLLOW_UP_MS),
        )
    }

    /** One server turn; null when pawn-server can't answer (the breaker then skips it for a while). */
    override suspend fun tryConverse(text: String, ctx: SkillContext): SkillResult? {
        val s = settings(ctx) ?: return null
        if (listening != Listening.OFF) { // "È tutto?" was not answered: they simply went on
            told += text
            return keepListening()
        }
        if (breaker.open(s.url) != null) { failures++; return null }
        val it = ctx.lang == Lang.IT
        val answer = try {
            val conv = ensureConversation(s, ctx)
            val level = if (access(ctx)?.unlocked == true) "full" else "chat"
            if (level == "full") access(ctx)?.touch()
            withContext(Dispatchers.IO) {
                clientFactory(s).voice(
                    conv, text, access = level, lang = ctx.lang.code,
                    deviceId = s.deviceId.ifBlank { null }, model = s.model.ifBlank { null },
                )
            }
        } catch (e: PawnServerException) {
            failures++
            val unreachable = e.code == null && (e.message ?: "").startsWith("unreachable")
            breaker.trip(s.url, e.message ?: "error", if (unreachable) DOWN_UNREACHABLE_MS else DOWN_ERROR_MS)
            return null
        }
        failures = 0
        breaker.reset()
        answer.model?.let { m -> serverModel = m }
        if ("lock" in answer.controls) access(ctx)?.lock()
        // "end" releases the floor; the rolling session stays open for the next wake.
        val ends = "end" in answer.controls
        if (ends) release()
        val (speech, display) = voiceFirst(answer, it)
        lastDisplay = display
        return SkillResult(
            Speech.Text(speech),
            card = display?.let { Card.Message("Pawn", it) },
            floor = if (ends) Floor.Release else Floor.Hold(FOLLOW_UP_MS),
            endSession = ends,
        )
    }

    /** "Continua qui": claim the newest conversation another assistant holds and keep the floor. */
    private suspend fun resume(ctx: SkillContext): SkillResult {
        val s = settings(ctx) ?: return notConfigured(ctx)
        val it = ctx.lang == Lang.IT
        val device = s.deviceId.ifBlank { null }
        val thread = (try {
            withContext(Dispatchers.IO) {
                val client = clientFactory(s)
                val found = client.activeThread(excludeDevice = device) ?: return@withContext null
                if (device != null) client.claim(found.conversation, device).let { c -> c.copy(lastAnswer = c.lastAnswer ?: found.lastAnswer, fromDevice = c.fromDevice ?: found.deviceName) }
                else found.copy(fromDevice = found.deviceName)
            }
        } catch (e: PawnServerException) {
            return SkillResult.say(if (it) "Non riesco a riprendere quella conversazione." else "I can't pick that conversation up.")
        }) ?: return SkillResult.say(if (it) "Non c'è una conversazione da riprendere." else "There's no conversation to pick up.")
        access(ctx)?.lock() // access never travels with a conversation
        conversation = thread.conversation; stale = false; failures = 0
        lastDisplay = null
        val from = thread.fromDevice?.let { d -> if (it) " da $d" else " from $d" }.orEmpty()
        val last = firstSentence(thread.lastAnswer.orEmpty())
        val head = if (it) "Riprendo$from." else "Picking up$from."
        val speech = if (last.isEmpty()) head else "$head ${if (it) "Ero rimasto a:" else "Last thing I said:"} $last"
        return SkillResult(
            Speech.Text(speech),
            card = thread.lastAnswer?.takeIf { a -> a.isNotBlank() }?.let { a -> Card.Message("Pawn", a) },
            floor = Floor.Hold(FOLLOW_UP_MS),
        )
    }

    private fun firstSentence(text: String, limit: Int = 160): String {
        val flat = text.split(Regex("\\s+")).filter { w -> w.isNotEmpty() }.joinToString(" ")
        val m = Regex("^(.+?[.!?])(\\s|$)").find(flat)
        val out = m?.groupValues?.get(1) ?: flat
        return if (out.length <= limit) out else out.take(limit - 1).trimEnd() + "…"
    }

    /**
     * Voice comes first: speak only what is meant to be spoken, and send detail to the screen.
     * An older server may still return the agent's `[tool] …` trail as the answer: never read that
     * aloud; show it and say where it is.
     */
    private fun voiceFirst(a: VoiceAnswer, it: Boolean): Pair<String, String?> {
        val text = a.text.trim()
        if (text.startsWith("[tool]")) {
            val shown = text.lines().joinToString("\n") { l -> l.removePrefix("[tool] ").let { x -> "- $x" } }
            return (if (it) "Ho trovato dei risultati, ma non una risposta da leggere: li vedi sullo schermo."
            else "I found results but no answer to read: they're on the screen.") to listOfNotNull(a.display, shown).joinToString("\n\n")
        }
        return text.ifBlank { if (it) "Non ho una risposta." else "I have no answer." } to a.display
    }

    override suspend fun cancel(ctx: SkillContext): SkillResult? {
        if (listening != Listening.OFF) {
            forgetStory()
            return SkillResult.say(if (ctx.lang.canonical == Lang.IT) "Ok, lascio perdere." else "Okay, forget it.")
        }
        if (conversation == null || stale) return null
        release()
        return SkillResult.say(if (ctx.lang == Lang.IT) "Ok, chiudo la conversazione." else "Okay, closing the conversation.")
            .copy(floor = Floor.Release, endSession = true)
    }

    private fun notConfigured(ctx: SkillContext) = SkillResult.say(
        if (ctx.lang == Lang.IT) "Il server di pawn non è configurato." else "The pawn server is not configured.",
    ).copy(floor = Floor.Release)

    companion object {
        /**
         * What pawn-server can do with voice conversations today: one rolling session per device (open,
         * new, claim). Listing, forking and deleting need server endpoints that don't exist yet.
         */
        val CAPABILITIES = PawnCapabilities(list = false, fork = false, delete = false)
        const val FOLLOW_UP_MS = 8000L
        const val MAX_FAILURES = 3
        const val UNLOCK_WAIT_MS = 30_000L
        const val DOWN_UNREACHABLE_MS = 60_000L
        const val DOWN_ERROR_MS = 20_000L

        /** Listen mode: the pause that asks "È tutto?", and how long that waits before sending. */
        const val LISTEN_PAUSE_MS = 4000L
        const val LISTEN_ANSWER_MS = 10_000L
        private const val MAX_CONTENT = 20_000
        /** The start phrase is the whole request, not a word inside a sentence. */
        private const val MAX_START_WORDS = 6
        private const val MAX_ANSWER_WORDS = 5

        private const val LEAD = "^(?:(?:ok|okay|allora|senti|dai|ehi|hey|ciao|pawn|bene|va bene|ascolta) )*"
        private const val TELL = "(?:ti (?:racconto|devo (?:dire|raccontare))|ascoltami|stammi a sentire|fammi (?:parlare|spiegare|raccontare)" +
            "|let me (?:tell you|explain|talk)|listen to me|hear me out)"
        /** "Ascoltami sempre" is hands-free. */
        private val ALWAYS = Regex("\\b(?:sempre|always)\\b")
        private val LISTEN = Regex("\\b$TELL\\b")
        private val LISTEN_OPENS = Regex("$LEAD$TELL\\b")
        private val START_OPENS = Regex(
            LEAD + "(?:parliamo|chiacchieriamo|conversiamo" +
                "|(?:(?:vorrei|voglio|volevo) )?(?:inizia\\w*|avvia\\w*|comincia\\w*|facciamo|fare|apri|start|begin|open|have)" +
                " (?:una |la |a |the )?(?:conversazione|chiacchierata|conversation|chat)" +
                "|let s (?:talk|chat)|(?:vorrei|voglio|volevo) (?:parlare|conversare|parlarti))\\b",
        )
        private const val FINISHED = "(?:questo )?e tutto|ho finito|finito|fatto|basta cosi|that s (?:all|it)|i m done|done"
        private val DONE = Regex("^(?:(?:ecco|ok|okay|allora|bene|pawn|si) )*(?:$FINISHED|basta|stop|over)(?: (?:pawn|grazie|thanks))*$")
        private val YES = Regex(
            "^(?:(?:ok|okay|allora|pawn) )*(?:si|yes|yeah|yep|esatto|certo|va bene|vai|manda|invia|$FINISHED|send it|go ahead)\\b ?(?<rest>.*)$",
        )
        private val MORE = Regex("^(?:(?:ok|allora|pawn) )*(?:no|non ancora|aspetta|un attimo|not yet|wait|hold on)\\b ?(?<rest>.*)$")
        private val DROP = Regex(
            "^(?:(?:ok|allora|no|pawn) )*(?:lascia (?:perdere|stare)|annulla|cancella|dimentica|butta via" +
                "|never ?mind|forget it|scrap (?:it|that)|cancel|throw it away)(?: (?:tutto|everything|all))?$",
        )
    }
}

/** Listen mode: taking in a story, or having asked "È tutto?". */
enum class Listening { OFF, TAKING_IN, ASKING }

/** The current conversation: its server key, the model that answered last, and whether it is held now. */
data class PawnSessionInfo(val conversation: String? = null, val model: String? = null, val live: Boolean = false, val listening: Listening = Listening.OFF)

/** Session operations the server supports, so the app can grey out the rest. */
data class PawnCapabilities(val list: Boolean, val fork: Boolean, val delete: Boolean)
