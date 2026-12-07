package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.ConversationHandOff
import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.Numbers
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.intent
import kotlinx.coroutines.CancellationException

/**
 * Pawn library playback (narrated articles, collections, the user's music), streamed from pawn-server.
 * A port of the Linux assistant's `media` command: the same fast-path rules and intent ids. Plain
 * "music" stays the radio's; "my music" is the library.
 */
class MediaSkill(
    /** The app's player; also reachable as a [PlaybackControl] service (tests). Needed by [active]. */
    private val playback: PlaybackControl? = null,
) : Skill {
    override val manifest = SkillManifest(
        id = "media",
        name = mapOf(Lang.IT to "Libreria", Lang.EN to "Library"),
        summary = mapOf(Lang.IT to "riprodurre gli articoli e la musica della tua libreria", Lang.EN to "play articles and music from your library"),
    )

    override val intents = listOf(
        intent("media.play") {
            description = "The user wants to listen to something from their Pawn library: the latest saved article, " +
                "a collection/playlist/album, their own music, the listen queue, or an article about a topic"
            slot("what", SlotType.Choice(WHAT.associateWith { emptyList() }), "latest | music | listen | unread | collection | query", required = false)
            slot("name", SlotType.FreeText(), "Collection name or article topic", required = false)
            slot("kind", SlotType.Choice(mapOf("article" to emptyList(), "audio" to emptyList())), "article or audio", required = false)
            phrase = false
        },
        intent("media.pause") { description = "The user wants to pause what is playing"; phrase = false },
        intent("media.resume") { description = "The user wants to resume paused playback"; phrase = false },
        intent("media.next") { description = "The user wants the next track or item"; phrase = false },
        intent("media.prev") { description = "The user wants the previous track or to restart this one"; phrase = false },
        intent("media.seek") {
            description = "The user wants to jump forward or back in what is playing"
            slot("seconds", SlotType.Integer(min = -36_000, max = 36_000), "Seconds to jump; negative = back")
            phrase = false
        },
        intent("media.stop") { description = "The user wants to stop library playback"; phrase = false },
        intent("media.now") { description = "The user asks what is playing"; phrase = false },
    )

    override fun fastMatch(text: String, lang: Lang): FastMatch? {
        // "basta ascoltare" also switches hands-free off (Android only): ours only while something plays.
        if (text in MediaRules.SHARED_WITH_HANDSFREE && !active()) return null
        return MediaRules.match(text, lang)
    }

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val player = player(ctx)
            ?: return SkillResult.say(ctx.t("Non posso riprodurre audio qui.", "I can't play audio here."))
        val st = player.state.value
        val library = st.source == PlaybackSource.MEDIA
        val nothing = ctx.t("Non c'è niente in riproduzione.", "Nothing is playing.")
        return when (call.intentId) {
            "media.play" -> play(call, ctx, player)
            "media.pause" -> if (!st.playing) SkillResult.say(nothing) else {
                player.pause(); SkillResult.say(ctx.t("In pausa.", "Paused."))
            }
            "media.resume" -> when {
                st.playing -> { player.resume(); SkillResult.say(ctx.t("Riprendo.", "Resuming.")) }
                // Nothing loaded: resume where the server says we were.
                else -> play(call.copy(slots = emptyMap()), ctx, player)
            }
            "media.next" -> if (!library) SkillResult.say(nothing) else {
                if (player.next()) SkillResult.Silent else SkillResult.say(ctx.t("Era l'ultimo.", "That was the last one."))
            }
            "media.prev" -> if (!library) SkillResult.say(nothing) else { player.prev(); SkillResult.Silent }
            "media.seek" -> if (!library) SkillResult.say(nothing) else {
                val s = call.slot<Int>("seconds")
                if (s == null || s == 0) SkillResult.say(ctx.t("Di quanto?", "By how much?")) else { player.seekBy(s); SkillResult.Silent }
            }
            "media.stop" -> if (!library) SkillResult.say(nothing) else {
                player.stop(); SkillResult.say(ctx.t("Fermato.", "Stopped."))
            }
            "media.now" -> SkillResult.say(now(ctx, player))
            else -> SkillResult.Silent
        }
    }

    private suspend fun play(call: Invocation, ctx: SkillContext, player: PlaybackControl): SkillResult {
        val library = ctx.services.get<MediaLibrary>()
        if (library == null || !library.linked()) {
            return SkillResult.say(ctx.t("Questo assistente non è collegato a Pawn.", "This assistant isn't linked to Pawn."))
        }
        val got = try {
            library.resolve(MediaRules.target(call.slots), ctx.lang)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SkillResult.say(ctx.t("Non riesco a raggiungere Pawn.", "I can't reach Pawn."))
        }
        if (got.queue.isNotEmpty()) {
            player.playQueue(got.queue)
            return SkillResult.say(got.say)
        }
        if (got.pending) return SkillResult.say(got.say)
        // Nothing matched a direct command: let Pawn's conversation look for it. The floor stays put:
        // a follow-up reaches the conversation through the reply chain anyway.
        val handed = ctx.services.get<ConversationHandOff>()?.ask(call.utterance, ctx)
        return handed?.copy(floor = Floor.Keep) ?: SkillResult.say(got.say)
    }

    private fun now(ctx: SkillContext, player: PlaybackControl): String {
        val st = player.state.value
        return when (st.source) {
            PlaybackSource.NONE -> ctx.t("Non c'è niente in riproduzione.", "Nothing is playing.")
            PlaybackSource.RADIO -> if (st.nowPlaying.isNotBlank()) {
                ctx.t("Su ${st.title}: ${st.nowPlaying}.", "On ${st.title}: ${st.nowPlaying}.")
            } else {
                ctx.t("Stai ascoltando ${st.title}.", "You're listening to ${st.title}.")
            }
            PlaybackSource.MEDIA -> if (st.artist.isNotBlank()) {
                ctx.t("${st.title}, di ${st.artist}.", "${st.title}, by ${st.artist}.")
            } else {
                val left = st.remaining
                val tail = if (left > 0) ctx.t(" Poi altri $left.", " $left more after this.") else ""
                ctx.t("Stai ascoltando ${st.title}.", "You're listening to ${st.title}.") + tail
            }
        }
    }

    private fun player(ctx: SkillContext) = ctx.services.get<PlaybackControl>() ?: playback

    override suspend fun cancel(ctx: SkillContext): SkillResult? {
        val player = player(ctx) ?: return null
        if (player.state.value.source != PlaybackSource.MEDIA) return null
        player.stop()
        return SkillResult.say(ctx.t("Riproduzione fermata.", "Playback stopped."))
    }

    override fun active(): Boolean = playback?.state?.value?.source == PlaybackSource.MEDIA

    companion object {
        val WHAT = listOf("latest", "music", "listen", "unread", "collection", "query")
    }
}

internal fun SkillContext.t(it: String, en: String) = if (lang.canonical == Lang.IT) it else en

/** The Linux assistant's media fast-path rules, on normalised text. */
object MediaRules {
    private const val PLAY = "(?:metti(?:mi)?|ascolta(?:re)?|ascoltiamo|fammi sentire|fammi ascoltare|riprodu(?:ci|ce|ca)" +
        "|fai partire|avvia|suona(?:mi)?|leggimi|play|put on|listen to|start)"
    private const val ART = "(?:(?:il|lo|la|i|gli|le|l|un|una|the|a)\\s+)*"
    private val PLAY_RE = Regex("^$PLAY\\s+$ART(?<rest>.+)$")
    private val LATEST_RE = Regex(
        "^(?:mio\\s+|my\\s+)?(?:ultim[oa]|latest|last|most recent|newest)\\s+" +
            "(?<what>articolo|articoli|article|articles|cosa salvata|thing i saved|narrazione|narration" +
            "|brano|canzone|track|song|podcast|episodio|episode)(?:\\s+salvat[oa])?$",
    )
    private val COLLECTION_RE = Regex(
        "^(?:mia\\s+|my\\s+)?(?:collezione|raccolta|playlist|album|collection)\\s+(?:di\\s+|del\\s+|della\\s+|of\\s+)?(?<name>.+)$",
    )
    private val QUERY_RE = Regex(
        "^(?:mio\\s+|my\\s+)?(?:articolo|article|narrazione|narration|podcast)\\s+" +
            "(?:su|sul|sulla|sugli|sulle|di|del|della|about|on)\\s+(?<q>.+)$",
    )
    private val AUDIO_WORDS = setOf("brano", "canzone", "track", "song", "podcast", "episodio", "episode")
    // Plain "music" / "la musica" stays the radio's; "my music" is the library.
    private val MUSIC = setOf("mia musica", "musica mia", "mie canzoni", "miei brani", "my music", "my songs", "my tracks")
    private val LISTEN = setOf(
        "coda di ascolto", "coda d ascolto", "lista di ascolto", "cose da ascoltare", "listen queue", "listening queue",
        "reading queue", "my library", "libreria", "mia libreria", "library",
    )
    private val PAUSE = setOf("pausa", "metti in pausa", "metti pausa", "pausa la musica", "pause", "pause it", "pause playback", "pause the music")
    private val RESUME = setOf(
        "riprendi", "riprendi la riproduzione", "riprendi la musica", "riprendi l ascolto", "continua la riproduzione",
        "continua ad ascoltare", "togli la pausa", "resume", "resume playback", "unpause", "keep playing",
    )
    private val NEXT = setOf(
        "prossimo", "prossimo brano", "prossima", "il prossimo", "successivo", "brano successivo", "salta", "salta questo",
        "next", "next track", "next one", "skip", "skip this", "skip it",
    )
    private val PREV = setOf(
        "precedente", "brano precedente", "quello prima", "torna indietro", "indietro", "previous", "previous track", "go back", "back",
    )
    private val STOP = setOf(
        "ferma la riproduzione", "stop playback", "stop playing", "ferma la lettura", "ferma l ascolto", "stop the playback", "basta ascoltare",
    )
    private val NOW = setOf(
        "cosa sta suonando", "che cosa sta suonando", "cosa sto ascoltando", "che cosa sto ascoltando", "cosa stai riproducendo",
        "che brano e", "cos e questo", "whats playing", "what s playing", "what is playing", "what am i listening to", "what is this",
    )
    private val SEEK_RE = Regex(
        "^(?:vai\\s+|salta\\s+|skip\\s+|go\\s+|jump\\s+)?(?<dir>avanti|indietro|forward|back|ahead|backward)\\s+(?:di\\s+|by\\s+)?(?<amount>.+)$",
    )
    private val BACK = setOf("indietro", "back", "backward")
    val SHARED_WITH_HANDSFREE = setOf("basta ascoltare")

    fun match(text: String, lang: Lang): FastMatch? {
        when (text) {
            in PAUSE -> return FastMatch("media.pause")
            in RESUME -> return FastMatch("media.resume")
            in NEXT -> return FastMatch("media.next")
            in PREV -> return FastMatch("media.prev")
            in STOP -> return FastMatch("media.stop")
            in NOW -> return FastMatch("media.now")
        }
        SEEK_RE.matchEntire(text)?.let { m ->
            val amount = m.groups["amount"]!!.value
            val seconds = Numbers.parseDuration(amount, lang) ?: Numbers.parseDuration(amount, if (lang.canonical == Lang.IT) Lang.EN else Lang.IT)
            if (seconds != null && seconds > 0) {
                val sign = if (m.groups["dir"]!!.value in BACK) -1 else 1
                return FastMatch("media.seek", mapOf("seconds" to sign * seconds))
            }
        }
        PLAY_RE.matchEntire(text)?.let { m ->
            slotsFor(m.groups["rest"]!!.value.trim())?.let { return FastMatch("media.play", it) }
        }
        return null
    }

    /** The words after the play verb → `media.play` slots (null = not ours). */
    fun slotsFor(rest: String): Map<String, Any>? {
        if (rest in MUSIC) return mapOf("what" to "music")
        if (rest in LISTEN) return mapOf("what" to "listen")
        LATEST_RE.matchEntire(rest)?.let { m ->
            val kind = if (m.groups["what"]!!.value in AUDIO_WORDS) "audio" else "article"
            return mapOf("what" to "latest", "kind" to kind)
        }
        COLLECTION_RE.matchEntire(rest)?.let { return mapOf("what" to "collection", "name" to it.groups["name"]!!.value.trim()) }
        QUERY_RE.matchEntire(rest)?.let { return mapOf("what" to "query", "name" to it.groups["q"]!!.value.trim(), "kind" to "article") }
        return null
    }

    /** Slots → the `/media/resolve` target. Empty = "resume where I was" (the server's default). */
    fun target(slots: Map<String, Any>): Map<String, Any> {
        val what = slots["what"]?.toString()?.trim()?.lowercase().orEmpty()
        val name = slots["name"]?.toString()?.trim().orEmpty()
        val kind = slots["kind"]?.toString()?.trim()?.lowercase().orEmpty()
        val target = mutableMapOf<String, Any>()
        when {
            what == "latest" -> target["latest"] = true
            what in setOf("music", "listen", "unread") -> target["shelf"] = what
            what == "collection" && name.isNotEmpty() -> target["collection"] = name
            name.isNotEmpty() -> target["query"] = name
        }
        if (kind == "article" || kind == "audio") target["kind"] = kind
        return target
    }
}
