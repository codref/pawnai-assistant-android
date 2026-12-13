package com.pawnai.assistant.skills.radio

import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Numbers
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.Text
import com.pawnai.assistant.sdk.intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Radio settings the app keeps (Settings → Playback). */
interface RadioStore {
    /** Spoken name → TuneIn guide id ("deejay" → "s114685"). */
    val presets: Map<String, String>
    /** "accendi la radio" with no last station. */
    val defaultStation: String
    /** Hits whose location/language contain one of these are tried first ("italy", "italian"). */
    val prefer: List<String>
    fun last(): Station?
    fun saveLast(station: Station)

    object None : RadioStore {
        override val presets = emptyMap<String, String>()
        override val defaultStation = ""
        override val prefer = emptyList<String>()
        override fun last(): Station? = null
        override fun saveLast(station: Station) {}
    }
}

/**
 * Web radio from TuneIn, played by the app's player. A port of the Linux assistant's `radio` command:
 * the same fast-path rules (stations need a hint such as "radio"/"fm" or a preset name), station
 * ranking ([nameScore], then the preferred country) and intent ids.
 */
class RadioSkill(
    private val store: RadioStore = RadioStore.None,
    private val tunein: TuneIn = TuneIn(),
    /** The app's player; also reachable as a [PlaybackControl] service (tests). Needed by [active]. */
    private val playback: PlaybackControl? = null,
) : Skill {
    override val manifest = SkillManifest(
        id = "radio",
        name = mapOf(Lang.IT to "Radio", Lang.EN to "Radio"),
        summary = mapOf(Lang.IT to "mettere la radio", Lang.EN to "play the radio"),
        cues = mapOf(Lang.IT to listOf("radio", "stazione", "sintonizza*", "musica"), Lang.EN to listOf("radio", "station", "tune in", "music")),
    )

    override val intents = listOf(
        intent("radio.play") {
            description = "The user wants to listen to a radio station or music (station name if said)"
            slot("station", SlotType.FreeText(), "The station name, e.g. radio capital, rtl 102.5, bbc radio 1", required = false)
            examples("metti radio capital", "accendi la radio", "metti un po' di musica", "play bbc radio 2")
            phrase = false
        },
        intent("radio.stop") {
            description = "The user wants to turn off the radio or the music"
            phrases(Lang.IT, "(spegni|ferma|chiudi) la (radio|musica)", "basta (musica|radio)", "stop [alla] radio")
            phrases(Lang.EN, "(turn off|stop|switch off) the (radio|music)", "stop radio", "radio off")
            phrase = false
        },
        intent("radio.info") {
            description = "The user asks what is playing on the radio or which station it is"
            phrases(Lang.IT, "che canzone e [questa]", "che radio e [questa]", "cosa stiamo ascoltando", "che stazione e [questa]")
            phrases(Lang.EN, "what song is this", "which station is this", "what station is this")
            phrase = false
        },
    )

    override fun fastMatch(text: String, lang: Lang): FastMatch? {
        val play = PLAY_RE.matchEntire(text)
        val bare = if (play == null) BARE_RE.matchEntire(text) else null
        var rest = (play ?: bare)?.groups?.get("rest")?.value?.trim() ?: return null
        if (bare != null) rest = "radio $rest"
        if (rest in GENERIC || rest in setOf("la radio", "la musica")) return FastMatch("radio.play")
        if (STATION_HINT.containsMatchIn(rest) || key(rest) in presetKeys()) return FastMatch("radio.play", mapOf("station" to rest))
        return null
    }

    private fun presetKeys() = store.presets.keys.map(::key).toSet()

    private fun player(ctx: SkillContext) = ctx.services.get<PlaybackControl>() ?: playback

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val player = player(ctx) ?: return SkillResult.say(ctx.t("Non posso riprodurre audio qui.", "I can't play audio here."))
        return when (call.intentId) {
            "radio.play" -> play(call.slot<String>("station")?.trim().orEmpty(), ctx, player)
            "radio.stop" -> if (player.state.value.source != PlaybackSource.RADIO) {
                SkillResult.say(ctx.t("La radio è già spenta.", "The radio is already off."))
            } else {
                player.stop(); SkillResult.say(ctx.t("Radio spenta.", "Radio off."))
            }
            "radio.info" -> SkillResult.say(info(ctx, player))
            else -> SkillResult.Silent
        }
    }

    private suspend fun play(query: String, ctx: SkillContext, player: PlaybackControl): SkillResult {
        val found = try {
            withContext(Dispatchers.IO) { resolve(query) }
        } catch (e: TuneInException) {
            return SkillResult.say(ctx.t("TuneIn non risponde.", "TuneIn is not responding."))
        }
        if (found == null) {
            return SkillResult.say(
                if (query.isEmpty()) ctx.t("Quale stazione?", "Which station?")
                else ctx.t("Non trovo quella stazione.", "I can't find that station."),
            )
        }
        val (station, urls) = found
        player.playRadio(station.guideId, station.name, urls, station.nowPlaying, station.logo, station.subtext)
        store.saveLast(station)
        return SkillResult.say(ctx.t("Metto ${station.name}.", "Playing ${station.name}."))
    }

    private suspend fun info(ctx: SkillContext, player: PlaybackControl): String {
        val st = player.state.value
        if (st.source != PlaybackSource.RADIO) return ctx.t("La radio è spenta.", "The radio is off.")
        var now = st.nowPlaying
        if (now.isBlank() && st.stationId.isNotBlank()) {
            now = runCatching { withContext(Dispatchers.IO) { tunein.describe(st.stationId) } }.getOrNull()
                ?.let { listOf(it.currentArtist, it.currentSong).filter(String::isNotBlank).joinToString(" — ") }.orEmpty()
        }
        return if (now.isNotBlank()) ctx.t("Su ${st.title}: $now.", "On ${st.title}: $now.")
        else ctx.t("Stai ascoltando ${st.title}.", "You're listening to ${st.title}.")
    }

    /** A station and its stream URLs for [query] (empty = the last station, then the default). */
    internal suspend fun resolve(queryIn: String): Pair<Station, List<String>>? {
        var query = queryIn
        if (query.isEmpty()) {
            store.last()?.let { last ->
                val urls = tunein.tune(last.guideId)
                if (urls.isNotEmpty()) return last to urls
            }
            query = store.defaultStation.takeIf { it.isNotBlank() } ?: return null
        }
        val presets = store.presets.mapKeys { key(it.key) }
        val gid = presets[key(query)] ?: query.trim().takeIf { GUIDE_ID.matches(it) }
        if (gid != null) {
            val urls = tunein.tune(gid)
            if (urls.isEmpty()) return null
            val name = query.trim().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            val info = runCatching { tunein.describe(gid) }.getOrNull()
            return Station(gid, info?.name?.takeIf { it.isNotBlank() } ?: name, subtext = info?.slogan.orEmpty(), logo = info?.logo.orEmpty()) to urls
        }
        var hits = matching(query, tunein.search(query))
        if (hits.isEmpty()) {
            // "radio pippo" → "pippo"; "pippo" → "radio pippo".
            val bare = key(query)
            val alt = if (bare != Text.normalize(query)) bare else "radio $bare"
            hits = matching(query, tunein.search(alt))
        }
        if (hits.isEmpty()) return null
        for (st in preferred(hits).take(MAX_CANDIDATES)) {
            val urls = tunein.tune(st.guideId)
            if (urls.isNotEmpty()) return st to urls
        }
        return null
    }

    /** Hits whose location or language matches [RadioStore.prefer] first (TuneIn search is not localised). */
    private suspend fun preferred(hits: List<Station>): List<Station> {
        val prefer = store.prefer.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (prefer.isEmpty() || hits.size < 2) return hits
        val top = hits.take(COUNTRY_PROBE)
        val local = coroutineScope {
            top.map { st ->
                async(Dispatchers.IO) {
                    val info = runCatching { tunein.describe(st.guideId) }.getOrNull() ?: return@async false
                    val where = "${info.location} | ${info.language}".lowercase()
                    prefer.any { it in where }
                }
            }.awaitAll()
        }
        val first = top.filterIndexed { i, _ -> local[i] }
        return first + hits.filter { it !in first }
    }

    override suspend fun cancel(ctx: SkillContext): SkillResult? {
        val player = player(ctx) ?: return null
        if (player.state.value.source != PlaybackSource.RADIO) return null
        player.stop()
        return SkillResult.say(ctx.t("Radio spenta.", "Radio off."))
    }

    override fun active(): Boolean = playback?.state?.value?.source == PlaybackSource.RADIO

    override fun situation(ctx: SkillContext) = if (active()) "the radio is playing" else null

    companion object {
        const val MAX_CANDIDATES = 4
        const val COUNTRY_PROBE = 6
        /** Below this a search hit is not the station that was asked for. */
        const val MIN_NAME_SCORE = 0.8
        const val GENERIC_WEIGHT = 0.3

        private const val VERBS = "(?:metti(?:mi)?|accendi|ascolta(?:re)?|ascoltiamo|fammi sentire|fammi ascoltare" +
            "|riprodu(?:ci|ce|ca)|suona(?:mi)?|avvia|fai partire|manda" +
            "|sintonizza(?:ti)?(?:\\s+su)?|vai su|play|put on|turn on|tune in to|tune to|listen to)"
        private val PLAY_RE = Regex("^$VERBS\\s+(?:(?:un po di|la|il|lo|una|uno|un|the|some|a)\\s+)?(?<rest>.+)$")
        private val BARE_RE = Regex("^(?:la\\s+)?radio\\s+(?<rest>.+)$")
        private val GENERIC = setOf("radio", "web radio", "musica", "music", "un po di musica", "the radio")
        private val STATION_HINT = Regex("\\b(radio|fm|stazione|station)\\b")
        private val GUIDE_ID = Regex("s\\d+")
        /** Words that say little about which station: matching them counts less. */
        private val GENERIC_WORDS = setOf("radio", "fm", "am", "web", "the", "la", "il", "lo", "di", "station", "stazione")
        private val ARTICLE_NUMBERS = setOf("un", "una", "uno", "a", "an")

        private fun tokens(text: String): List<String> = Text.normalize(text).split(' ').filter { it.isNotEmpty() }.map { tok ->
            if (tok.all(Char::isDigit) || tok in ARTICLE_NUMBERS) tok
            else (Numbers.parseWhole(tok, Lang.IT) ?: Numbers.parseWhole(tok, Lang.EN))?.toString() ?: tok // "due"/"two" → "2"
        }

        /**
         * How well a station [name] covers the spoken [query] (0–1). Every number in the query must be
         * in the name ("bbc radio 2" never matches "BBC Radio 1"); generic words weigh less.
         */
        fun nameScore(query: String, name: String): Double {
            val q = tokens(query)
            val n = tokens(name).toSet()
            if (q.isEmpty()) return 0.0
            if (q.any { t -> t.all(Char::isDigit) && t !in n }) return 0.0
            var total = 0.0
            var matched = 0.0
            for (tok in q) {
                val w = if (tok in GENERIC_WORDS) GENERIC_WEIGHT else 1.0
                total += w
                if (tok in n) matched += w
            }
            return if (total > 0) matched / total else 0.0
        }

        /** Hits named like [query], best first (stable). */
        fun matching(query: String, hits: List<Station>): List<Station> = hits
            .mapIndexed { i, st -> Triple(nameScore(query, st.name), i, st) }
            .filter { it.first >= MIN_NAME_SCORE }
            .sortedWith(compareBy({ -it.first }, { it.second }))
            .map { it.third }

        /** Preset / station comparison key: normalised, no leading "radio". */
        fun key(name: String) = Text.normalize(name).removePrefix("radio ").trim()
    }
}

internal fun SkillContext.t(it: String, en: String) = if (lang.canonical == Lang.IT) it else en
