package com.pawnai.assistant.playback

import android.content.Context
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
            .apply()
        _config.value = c
    }

    private fun read() = PlaybackConfig(
        volume = prefs.getInt(KEY_VOLUME, 70),
        presets = parsePresets(prefs.getString(KEY_PRESETS, "").orEmpty()),
        defaultStation = prefs.getString(KEY_DEFAULT, "").orEmpty(),
        prefer = prefs.getString(KEY_PREFER, null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: PlaybackConfig().prefer,
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val KEY_VOLUME = "volume"
        private const val KEY_PRESETS = "presets"
        private const val KEY_DEFAULT = "default_station"
        private const val KEY_PREFER = "prefer"
        private const val KEY_LAST = "last_station"

        fun parsePresets(text: String): Map<String, String> = text.lines().mapNotNull { line ->
            val name = line.substringBefore('=', "").trim()
            val id = line.substringAfter('=', "").trim()
            if (name.isEmpty() || !Regex("s\\d+").matches(id)) null else name to id
        }.toMap()

        fun formatPresets(p: Map<String, String>) = p.entries.joinToString("\n") { "${it.key} = ${it.value}" }
    }
}
