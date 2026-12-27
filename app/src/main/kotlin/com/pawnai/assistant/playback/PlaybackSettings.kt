package com.pawnai.assistant.playback

import android.content.Context
import com.pawnai.assistant.player.Crossfade
import com.pawnai.assistant.player.Equaliser
import com.pawnai.assistant.skills.radio.RadioStore
import com.pawnai.assistant.skills.radio.Station
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class PlaybackConfig(
    /** 0–100, library and radio. Ducked to a sixth while the assistant talks. */
    val volume: Int = 70,
    /** Spoken name → TuneIn guide id. */
    val presets: Map<String, String> = emptyMap(),
    val defaultStation: String = "",
    /** Location or language words to prefer among TuneIn hits ("italy, italian"). */
    val prefer: List<String> = listOf("italy", "italian"),
    /** Podcasts and narrations; music always plays at 1. */
    val speed: Float = 1f,
    /** Seconds one song melts into the next; 0 = off. */
    val crossfadeS: Int = 0,
    val equaliser: Boolean = false,
    /** Gain per band of the equaliser, dB. */
    val gains: List<Float> = Equaliser.fit(emptyList()),
    /** Quiet parts up, loud parts down. */
    val levelVolume: Boolean = false,
    val downloadOnWifiOnly: Boolean = true,
    /** Room for what was played lately, MB (from the next start of the app). */
    val cacheMb: Int = 512,
)

/** Settings → Playback, and the radio's memory (last station). Prefs file "playback". */
class PlaybackSettings(context: Context) : RadioStore {
    private val prefs = context.applicationContext.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(read())
    val config: StateFlow<PlaybackConfig> = _config.asStateFlow()
    val current get() = _config.value

    override val presets get() = current.presets
    override val defaultStation get() = current.defaultStation
    override val prefer get() = current.prefer

    override fun last(): Station? = prefs.getString(KEY_LAST, null)?.let { raw ->
        runCatching {
            val o = Json.parseToJsonElement(raw).jsonObject
            Station(o.str("id") ?: return null, o.str("name").orEmpty(), subtext = o.str("subtext").orEmpty(), logo = o.str("logo").orEmpty())
        }.getOrNull()
    }

    override fun saveLast(station: Station) {
        val o = buildJsonObject { put("id", station.guideId); put("name", station.name); put("subtext", station.subtext); put("logo", station.logo) }
        prefs.edit().putString(KEY_LAST, o.toString()).apply()
    }

    fun setVolume(v: Int) = save(current.copy(volume = v.coerceIn(0, 100)))
    fun setSpeed(v: Float) = save(current.copy(speed = v.coerceIn(0.5f, 3f)))
    fun setCrossfade(seconds: Int) = save(current.copy(crossfadeS = seconds.coerceIn(0, Crossfade.MAX_S)))
    fun setEqualiser(on: Boolean) = save(current.copy(equaliser = on))
    fun setGains(gains: List<Float>) = save(current.copy(gains = Equaliser.fit(gains)))
    fun setLevelVolume(on: Boolean) = save(current.copy(levelVolume = on))
    fun setDownloadOnWifiOnly(on: Boolean) = save(current.copy(downloadOnWifiOnly = on))
    fun setCacheMb(mb: Int) = save(current.copy(cacheMb = mb))
    fun setDefaultStation(s: String) = save(current.copy(defaultStation = s.trim()))
    fun setPrefer(text: String) = save(current.copy(prefer = text.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }))
    /** "deejay = s114685" per line. */
    fun setPresets(text: String) = save(current.copy(presets = parsePresets(text)))

    private fun save(c: PlaybackConfig) {
        prefs.edit()
            .putInt(KEY_VOLUME, c.volume)
            .putString(KEY_PRESETS, formatPresets(c.presets))
            .putString(KEY_DEFAULT, c.defaultStation)
            .putString(KEY_PREFER, c.prefer.joinToString(", "))
            .putFloat(KEY_SPEED, c.speed)
            .putInt(KEY_CROSSFADE, c.crossfadeS)
            .putBoolean(KEY_EQ, c.equaliser)
            .putString(KEY_GAINS, c.gains.joinToString(","))
            .putBoolean(KEY_LEVEL, c.levelVolume)
            .putBoolean(KEY_WIFI, c.downloadOnWifiOnly)
            .putInt(KEY_CACHE, c.cacheMb)
            .apply()
        _config.value = c
    }

    private fun read() = PlaybackConfig(
        volume = prefs.getInt(KEY_VOLUME, 70),
        presets = parsePresets(prefs.getString(KEY_PRESETS, "").orEmpty()),
        defaultStation = prefs.getString(KEY_DEFAULT, "").orEmpty(),
        prefer = prefs.getString(KEY_PREFER, null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: PlaybackConfig().prefer,
        speed = prefs.getFloat(KEY_SPEED, 1f),
        crossfadeS = prefs.getInt(KEY_CROSSFADE, 0),
        equaliser = prefs.getBoolean(KEY_EQ, false),
        gains = Equaliser.fit(prefs.getString(KEY_GAINS, "").orEmpty().split(',').mapNotNull { it.toFloatOrNull() }),
        levelVolume = prefs.getBoolean(KEY_LEVEL, false),
        downloadOnWifiOnly = prefs.getBoolean(KEY_WIFI, true),
        cacheMb = prefs.getInt(KEY_CACHE, 512),
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val KEY_VOLUME = "volume"
        private const val KEY_PRESETS = "presets"
        private const val KEY_DEFAULT = "default_station"
        private const val KEY_PREFER = "prefer"
        private const val KEY_LAST = "last_station"
        private const val KEY_SPEED = "speed"
        private const val KEY_CROSSFADE = "crossfade_s"
        private const val KEY_EQ = "equaliser"
        private const val KEY_GAINS = "equaliser_gains"
        private const val KEY_LEVEL = "level_volume"
        private const val KEY_WIFI = "download_wifi_only"
        private const val KEY_CACHE = "cache_mb"

        fun parsePresets(text: String): Map<String, String> = text.lines().mapNotNull { line ->
            val name = line.substringBefore('=', "").trim()
            val id = line.substringAfter('=', "").trim()
            if (name.isEmpty() || !Regex("s\\d+").matches(id)) null else name to id
        }.toMap()

        fun formatPresets(p: Map<String, String>) = p.entries.joinToString("\n") { "${it.key} = ${it.value}" }
    }
}
