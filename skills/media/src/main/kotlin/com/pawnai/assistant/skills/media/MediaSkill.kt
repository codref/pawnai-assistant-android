package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.ConversationHandOff
import com.pawnai.assistant.sdk.Durations
import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.Numbers
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.intent
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.sdk.tidyTitle
import java.util.Locale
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
        cues = mapOf(
            Lang.IT to listOf("riproduzione", "riproduci", "brano", "canzone", "collezione", "playlist", "in pausa", "ultimo articolo", "alla coda", "in coda", "avanti di", "indietro di"),
            Lang.EN to listOf("playback", "track", "song", "collection", "playlist", "pause", "latest article", "last article", "queue", "skip"),
        ),
    )

    override val intents = listOf(
        intent("media.play") {
            examples("riproduci la collezione rock", "fammi ascoltare l'ultimo articolo", "play my music")
            description = "The user wants to listen to something from their Pawn library: the latest saved article, " +
                "a collection/playlist/album, their own music, the listen queue, or an article about a topic"
            slot("what", SlotType.Choice(WHAT.associateWith { emptyList() }), "latest | music | listen | unread | collection | podcast (a show by name) | query", required = false)
            slot("name", SlotType.FreeText(), "Collection name or article topic", required = false)
            slot("kind", SlotType.Choice(mapOf("article" to emptyList(), "audio" to emptyList())), "article or audio", required = false)
            slot("shuffle", YES_NO, "yes = in random order", required = false)
            phrase = false
        },
        intent("media.queue") {
            examples("metti in coda la collezione rock", "add my latest article to the queue")
            description = "The user wants to add something from their Pawn library to what is playing: at the end of " +
                "the queue, or right after the current item"
            slot("what", SlotType.Choice(WHAT.associateWith { emptyList() }), "latest | music | listen | unread | collection | podcast (a show by name) | query", required = false)
            slot("name", SlotType.FreeText(), "Collection name, title or article topic", required = false)
            slot("kind", SlotType.Choice(mapOf("article" to emptyList(), "audio" to emptyList())), "article or audio", required = false)
            slot("at", SlotType.Choice(mapOf("end" to emptyList(), "next" to emptyList())), "end of the queue (default) or next", required = false)
            phrase = false
        },
        intent("media.pause") { description = "The user wants to pause what is playing"; phrase = false; examples("metti in pausa", "pause it") },
        intent("media.resume") { description = "The user wants to resume paused playback"; phrase = false; examples("riprendi la riproduzione", "resume playback") },
        intent("media.next") { description = "The user wants the next track or item"; phrase = false; examples("prossimo brano", "next track") },
        intent("media.prev") { description = "The user wants the previous track or to restart this one"; phrase = false; examples("brano precedente", "previous track") },
        intent("media.seek") {
            examples("vai avanti di un minuto", "go back twenty seconds")
            description = "The user wants to jump forward or back in what is playing"
            slot("seconds", SlotType.Integer(min = -36_000, max = 36_000), "Seconds to jump; negative = back")
            phrase = false
        },
        intent("media.stop") { description = "The user wants to stop library playback"; phrase = false; examples("ferma la riproduzione", "stop playback") },
        intent("media.now") { description = "The user asks what is playing"; phrase = false; examples("cosa c'è in riproduzione", "what's playing") },
        intent("media.shuffle") {
            examples("metti in ordine casuale", "turn off shuffle"); description = "The user wants what is playing in random order, or back in order"; phrase = false
            slot("on", YES_NO, "yes = random order, no = in order")
        },
        intent("media.repeat") {
            examples("ripeti questa canzone", "repeat the playlist"); description = "The user wants the current track, or the whole queue, to play again and again, or no more"; phrase = false
            slot("mode", SlotType.Choice(listOf("one", "all", "off").associateWith { emptyList() }), "one = this track, all = the queue, off")
        },
        intent("media.like") {
            examples("mi piace questa canzone", "remove this from my favourites"); description = "The user likes what is playing (add it to the favourites) or no longer does"; phrase = false
            slot("on", YES_NO, "yes = like, no = take it out")
        },
        intent("media.speed") {
            examples("velocità uno e mezzo", "play it faster"); description = "The user wants a podcast or an article read faster, slower or at a given speed"; phrase = false
            slot("speed", SlotType.FreeText(), "The speed: 0.5 to 3, 1 is normal", required = false)
            slot("change", SlotType.Choice(listOf("faster", "slower").associateWith { emptyList() }), "faster or slower, when no number is given", required = false)
        },
        intent("media.sleep") {
            examples("spegni la musica tra venti minuti", "stop after this episode"); description = "The user wants the music, radio or podcast to stop by itself later (a sleep timer)"; phrase = false
            slot("minutes", SlotType.Integer(min = 1, max = 600), "In how many minutes", required = false)
            slot("at", SlotType.Choice(listOf("track", "chapter", "off").associateWith { emptyList() }), "at the end of the track or the chapter; off = cancel the timer", required = false)
        },
        intent("media.here") { examples("riproduci qui", "play it here"); description = "The user wants what another device is playing to go on, on this phone"; phrase = false },
        intent("media.add") {
            examples("aggiungi questa canzone alla playlist relax", "add this to my gym playlist"); description = "The user wants what is playing added to one of their playlists"; phrase = false
            slot("playlist", SlotType.FreeText(), "The playlist's name")
        },
    )

    override fun fastMatch(text: String, lang: Lang): FastMatch? {
        // "basta ascoltare" also switches hands-free off (Android only): ours only while something plays.
        if (text in MediaRules.SHARED_WITH_HANDSFREE && !active()) return null
        PlayerRules.match(text, lang)?.let { if (!it.needsMusic || playback?.state?.value?.playing == true) return it.match }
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
            "media.queue" -> play(call, ctx, player, queue = if (call.slots["at"]?.toString() == "next") Queue.NEXT else Queue.END)
            "media.pause" -> if (!st.playing) SkillResult.say(nothing) else {
                player.pause(); SkillResult.say(ctx.t("In pausa.", "Paused."))
            }
            "media.resume" -> when {
                st.playing || player.canResume -> { player.resume(); SkillResult.say(ctx.t("Riprendo.", "Resuming.")) }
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
            "media.here" -> if (player.playHere()) SkillResult.Silent else SkillResult.say(ctx.t("Non c'è niente da portare qui.", "There is nothing to bring here."))
            in NEEDS_MUSIC -> if (!st.playing) SkillResult.say(nothing) else SkillResult.say(control(call, ctx, player))
            else -> SkillResult.Silent
        }
    }

    /** Shuffle, repeat, like, speed, sleep timer, playlist: what to answer when it is done. */
    private suspend fun control(call: Invocation, ctx: SkillContext, player: PlaybackControl): String {
        val st = player.state.value
        val library = st.source == PlaybackSource.MEDIA
        val yes = call.slots["on"]?.toString() != "no"
        val onlyLibrary = ctx.t("Con la radio non si può.", "The radio can't do that.")
        if (!library && call.intentId != "media.sleep") return onlyLibrary
        return when (call.intentId) {
            "media.sleep" -> {
                val minutes = call.slot<Int>("minutes")
                val at = call.slots["at"]?.toString()
                when {
                    at == "off" -> { player.sleepIn(0); ctx.t("Timer di spegnimento tolto.", "Sleep timer off.") }
                    at != null && library -> {
                        player.sleepAtEnd(chapter = at == "chapter")
                        if (at == "chapter") ctx.t("Mi fermo alla fine del capitolo.", "I'll stop at the end of the chapter.") else ctx.t("Mi fermo alla fine di questo.", "I'll stop after this one.")
                    }
                    at != null -> onlyLibrary
                    minutes == null || minutes <= 0 -> ctx.t("Tra quanto?", "In how long?")
                    else -> { player.sleepIn(minutes); ctx.t("Mi fermo tra ${Durations.speak(minutes * 60, ctx.lang)}.", "I'll stop in ${Durations.speak(minutes * 60, ctx.lang)}.") }
                }
            }
            "media.shuffle" -> { player.setShuffle(yes); if (yes) ctx.t("Ordine casuale.", "Shuffling.") else ctx.t("In ordine.", "Back in order.") }
            "media.repeat" -> {
                val mode = RepeatMode.of(call.slots["mode"]?.toString())
                player.setRepeat(mode)
                when (mode) {
                    RepeatMode.ONE -> ctx.t("Ripeto questo.", "Repeating this one.")
                    RepeatMode.ALL -> ctx.t("Ripeto tutto.", "Repeating everything.")
                    RepeatMode.OFF -> ctx.t("Non ripeto più.", "Repeat is off.")
                }
            }
            "media.like" -> when {
                !player.like(yes) -> ctx.t("Non riesco a raggiungere Pawn.", "I can't reach Pawn.")
                yes -> ctx.t("Aggiunto ai preferiti.", "Added to your favourites.")
                else -> ctx.t("Tolto dai preferiti.", "Removed from your favourites.")
            }
            "media.speed" -> speed(call, ctx, player)
            "media.add" -> {
                val name = call.slots["playlist"]?.toString()?.trim().orEmpty()
                val item = st.queue.getOrNull(st.index)?.itemId
                if (name.isEmpty() || item == null) ctx.t("In quale playlist?", "Which playlist?") else try {
                    val to = ctx.services.get<MediaLibrary>()?.addTo(name, item)
                    if (to != null) ctx.t("Aggiunto a $to.", "Added to $to.") else ctx.t("Non c'è una playlist $name.", "There's no playlist called $name.")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ctx.t("Non riesco a raggiungere Pawn.", "I can't reach Pawn.")
                }
            }
            else -> ""
        }
    }

    private suspend fun speed(call: Invocation, ctx: SkillContext, player: PlaybackControl): String {
        val st = player.state.value
        val on = st.queue.getOrNull(st.index)
        if (on != null && on.kind == "audio" && on.podcast.isEmpty()) return ctx.t("La musica va sempre alla sua velocità.", "Music always plays at its own speed.")
        val to = call.slots["speed"]?.toString()?.let { it.toFloatOrNull() ?: PlayerRules.speed(it)?.toFloat() }
            ?: when (call.slots["change"]?.toString()) { "faster" -> st.speed + 0.25f; "slower" -> st.speed - 0.25f; else -> return ctx.t("A che velocità?", "At what speed?") }
        val v = to.coerceIn(0.5f, 3f)
        player.setSpeed(v)
        val said = "%.2f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.')
        return if (v == 1f) ctx.t("Velocità normale.", "Normal speed.") else ctx.t("Velocità ${said.replace('.', ',')}.", "Speed $said.")
    }

    private enum class Queue { NONE, END, NEXT }

    /** `media.play` replaces what plays; `media.queue` adds to it ([queue]), or plays when nothing does. */
    private suspend fun play(call: Invocation, ctx: SkillContext, player: PlaybackControl, queue: Queue = Queue.NONE): SkillResult {
        val library = ctx.services.get<MediaLibrary>()
        if (library == null || !library.linked()) {
            return SkillResult.say(ctx.t("Questo assistente non è collegato a Pawn.", "This assistant isn't linked to Pawn."))
        }
        val got = try {
            val show = call.slots["name"]?.toString().takeIf { call.slots["what"] == "podcast" }
            val episodes = show?.let { library.episodes(it) }.orEmpty()
            if (episodes.isNotEmpty()) MediaResolved(ctx.t("Riproduco ${episodes[0].podcast}: ${episodes[0].name}.", "Playing ${episodes[0].podcast}: ${episodes[0].name}."), episodes, false)
            else library.resolve(MediaRules.target(call.slots - "at"), ctx.lang)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SkillResult.say(ctx.t("Non riesco a raggiungere Pawn.", "I can't reach Pawn."))
        }
        if (got.queue.isNotEmpty()) {
            val adding = queue != Queue.NONE && player.state.value.source == PlaybackSource.MEDIA
            when {
                !adding -> player.playQueue(got.queue)
                queue == Queue.NEXT -> player.playNext(got.queue)
                else -> player.playQueue(got.queue, append = true)
            }
            if (!adding) return SkillResult.say(got.say)
            val n = got.queue.size
            val first = got.queue.first().name
            return SkillResult.say(
                when {
                    queue == Queue.NEXT && n == 1 -> ctx.t("Dopo questo: $first.", "Up next: $first.")
                    queue == Queue.NEXT -> ctx.t("Dopo questo, $n elementi da $first.", "Up next: $n items, from $first.")
                    n == 1 -> ctx.t("In coda: $first.", "Queued: $first.")
                    else -> ctx.t("Aggiunti $n elementi alla coda.", "Added $n items to the queue.")
                },
            )
        }
        if (got.pending) return SkillResult.say(got.say)
        // Nothing matched a direct command: let Pawn's conversation look for it. The floor stays put:
        // a follow-up reaches the conversation through the reply chain anyway.
        val handed = ctx.services.get<ConversationHandOff>()?.ask(call.utterance, ctx)
        return handed?.copy(floor = Floor.Keep) ?: SkillResult.say(got.say)
    }

    private fun now(ctx: SkillContext, player: PlaybackControl): String {
        val st = player.state.value
        val title = tidyTitle(st.title)
        return when (st.source) {
            PlaybackSource.NONE -> ctx.t("Non c'è niente in riproduzione.", "Nothing is playing.")
            PlaybackSource.RADIO -> if (st.nowPlaying.isNotBlank()) {
                ctx.t("Su ${st.title}: ${st.nowPlaying}.", "On ${st.title}: ${st.nowPlaying}.")
            } else {
                ctx.t("Stai ascoltando ${st.title}.", "You're listening to ${st.title}.")
            }
            PlaybackSource.MEDIA -> if (st.artist.isNotBlank()) {
                ctx.t("$title, di ${st.artist}.", "$title, by ${st.artist}.")
            } else {
                val left = st.remaining
                val tail = if (left > 0) ctx.t(" Poi altri $left.", " $left more after this.") else ""
                ctx.t("Stai ascoltando $title.", "You're listening to $title.") + tail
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

    override fun situation(ctx: SkillContext) = when {
        !active() -> null
        playback?.state?.value?.paused == true -> "library playback is paused"
        else -> "something from the library is playing"
    }

    companion object {
        val WHAT = listOf("latest", "music", "listen", "unread", "collection", "podcast", "query")
        private val YES_NO = SlotType.Choice(listOf("yes", "no").associateWith { emptyList() })
        private val NEEDS_MUSIC = setOf("media.shuffle", "media.repeat", "media.like", "media.speed", "media.sleep", "media.add")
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
    private val SHUFFLE_PLAY_RE = Regex("^(?:shuffle|mescola)\\s+$ART(?<rest>.+)$")
    private val SHUFFLED_RE = Regex("^(?<rest>.+?)\\s+(?:in ordine casuale|in modo casuale|a caso|in shuffle|shuffled|on shuffle|in random order)$")
    /** "il podcast X", "l ultima puntata di X", "the latest episode of X". */
    private val SHOW_RE = Regex(
        "^(?:mio\\s+|my\\s+)?(?:podcast|(?:(?:ultim[oa]|latest|last|newest)\\s+)(?:puntata|episodio|episode)\\s+(?:del\\s+podcast\\s+|di\\s+|del\\s+|della\\s+|of\\s+))\\s*(?<name>.+)$",
    )
    // "stress fracture della mia libreria", "dalla libreria stress fracture", "X from my library".
    private const val FROM = "(?:dalla|della|nella|dall|dell|da|di|from|in|on)\\s+(?:la\\s+|the\\s+)?"
    private const val SHELF = "(?:mia\\s+|my\\s+)?(?:libreria|library|raccolta|collezione|coda di ascolto)"
    private val TITLE_THEN_LIBRARY_RE = Regex("^(?<q>.+?)\\s+$FROM$SHELF$")
    private val LIBRARY_THEN_TITLE_RE = Regex("^(?:$FROM)?$SHELF\\s+(?:il\\s+|lo\\s+|la\\s+|l\\s+|the\\s+)?(?<q>.+)$")
    /** A kind word in front of the title: "il brano X", "l articolo X", "the song X". */
    private val KIND_WORD_RE = Regex(
        "^(?:il\\s+|lo\\s+|la\\s+|l\\s+|the\\s+)?(?<k>brano|canzone|pezzo|traccia|podcast|episodio|articolo|narrazione|song|track|episode|article|narration)\\s+(?<q>.+)$",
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
        queue(text)?.let { return it }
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
        SHUFFLE_PLAY_RE.matchEntire(text)?.let { m -> slotsFor(m.groups["rest"]!!.value.trim())?.let { return FastMatch("media.play", it + ("shuffle" to "yes")) } }
        PLAY_RE.matchEntire(text)?.let { m ->
            slotsFor(m.groups["rest"]!!.value.trim())?.let { return FastMatch("media.play", it) }
        }
        return null
    }

    // "metti in coda X", "aggiungi X alla coda", "accoda X", "queue X", "add X to the queue".
    private val QUEUE_END_RE = listOf(
        Regex("^(?:metti|mettimi|aggiungi)\\s+in\\s+coda\\s+$ART(?<rest>.+)$"),
        Regex("^accoda(?:mi)?\\s+$ART(?<rest>.+)$"),
        Regex("^(?:aggiungi|metti)\\s+$ART(?<rest>.+?)\\s+(?:alla|in)\\s+coda$"),
        Regex("^(?:queue|queue up|enqueue)\\s+$ART(?<rest>.+)$"),
        Regex("^add\\s+$ART(?<rest>.+?)\\s+to\\s+(?:the\\s+|my\\s+)?queue$"),
    )
    // "metti X subito dopo", "dopo questo metti X", "play X next".
    private val QUEUE_NEXT_RE = listOf(
        Regex("^(?:metti|mettimi|riproduci|fammi sentire)\\s+$ART(?<rest>.+?)\\s+(?:subito dopo|dopo questo|dopo questa)$"),
        Regex("^(?:subito dopo|dopo questo|dopo questa)\\s+(?:metti|mettimi|riproduci)\\s+$ART(?<rest>.+)$"),
        Regex("^(?:play|put on)\\s+$ART(?<rest>.+?)\\s+next$"),
    )

    /** `media.queue`: anything named after a queue verb is from the library (a bare title is a search). */
    private fun queue(text: String): FastMatch? {
        for ((rules, at) in listOf(QUEUE_NEXT_RE to "next", QUEUE_END_RE to "end")) {
            for (re in rules) {
                val rest = re.matchEntire(text)?.groups?.get("rest")?.value?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val slots = slotsFor(rest) ?: mapOf("what" to "query", "name" to rest)
                return FastMatch("media.queue", slots + ("at" to at))
            }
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
        SHUFFLED_RE.matchEntire(rest)?.let { m -> slotsFor(m.groups["rest"]!!.value.trim())?.let { return it + ("shuffle" to "yes") } }
        QUERY_RE.matchEntire(rest)?.let { return mapOf("what" to "query", "name" to it.groups["q"]!!.value.trim(), "kind" to "article") }
        SHOW_RE.matchEntire(rest)?.let { return mapOf("what" to "podcast", "name" to it.groups["name"]!!.value.trim()) }
        // A title said with "the library": always ours, so the player (not the conversation) answers.
        val title = (TITLE_THEN_LIBRARY_RE.matchEntire(rest) ?: LIBRARY_THEN_TITLE_RE.matchEntire(rest))
            ?.groups?.get("q")?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        KIND_WORD_RE.matchEntire(title)?.let { m ->
            val kind = if (m.groups["k"]!!.value in setOf("articolo", "narrazione", "article", "narration")) "article" else "audio"
            return mapOf("what" to "query", "name" to m.groups["q"]!!.value.trim(), "kind" to kind)
        }
        return mapOf("what" to "query", "name" to title)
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
        if (slots["shuffle"] == "yes") target["shuffle"] = true
        return target
    }
}
