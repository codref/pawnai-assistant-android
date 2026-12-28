package com.pawnai.assistant.recording

import android.content.Context
import com.pawnai.assistant.bridge.KeystoreCrypto
import com.pawnai.assistant.recorder.GainSetting
import com.pawnai.assistant.recorder.RecorderConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings → Recording: the S3 bucket chunks go to and the PawnQueue topic that announces them (the
 * same as pawnai-recorder's). The access and secret keys are stored AES-GCM encrypted with a Keystore
 * key. Prefs file "recorder".
 */
class RecorderSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("recorder", Context.MODE_PRIVATE)
    private val crypto = KeystoreCrypto(ALIAS)
    private val _config = MutableStateFlow(read())
    /** Everything but the keys (see [config]). */
    val state: StateFlow<RecorderConfig> = _config.asStateFlow()

    /** The full config, keys decrypted, for a take. */
    fun config(): RecorderConfig = _config.value.copy(accessKey = secret(KEY_ACCESS), secretKey = secret(KEY_SECRET))
    val hasKeys get() = prefs.contains(KEY_ACCESS) && prefs.contains(KEY_SECRET)

    fun update(f: (RecorderConfig) -> RecorderConfig) {
        val c = f(_config.value)
        prefs.edit()
            .putString("endpoint", c.endpoint.trim()).putString("bucket", c.bucket.trim()).putString("region", c.region.trim())
            .putString("prefix", c.prefix.trim()).putBoolean("path_style", c.pathStyle).putString("topic", c.topic.trim())
            .putInt("chunk_seconds", c.chunkSeconds.coerceIn(10, 1800)).putString("publish_mode", c.publishMode)
            .putBoolean("verify_ssl", c.verifySsl).putBoolean("queue_enabled", c.queueEnabled)
            .putString("producer", c.producer.trim())
            .apply { c.threshold?.let { putFloat("threshold", it.toFloat()) } ?: remove("threshold") }
            .apply { c.crossFileThreshold?.let { putFloat("cross_file_threshold", it.toFloat()) } ?: remove("cross_file_threshold") }
            .apply { c.device?.let { putString("device", it) } ?: remove("device") }
            // Gone: SiYuan sync, and `analyze` (pawn-diarize has no such command; session_completed does it).
            .remove("sync_siyuan").remove("analyze").remove("analyze_mode").remove("analyze_model")
            .apply()
        _config.value = read()
    }

    /** Live takes (chunks sent for transcription as they are cut): the New-take sheet's default and chunk length. */
    data class Live(val byDefault: Boolean = false, val chunkSeconds: Int = 30)
    private val _live = MutableStateFlow(readLive())
    val live: StateFlow<Live> = _live.asStateFlow()

    fun updateLive(f: (Live) -> Live) {
        val l = f(_live.value)
        prefs.edit().putBoolean("live_default", l.byDefault).putInt("live_chunk_seconds", l.chunkSeconds.coerceIn(10, 300)).apply()
        _live.value = readLive()
    }

    private fun readLive() = Live(prefs.getBoolean("live_default", false), prefs.getInt("live_chunk_seconds", 30))

    /** Live insights: topics and cards on the recording card while a take runs. */
    data class Insights(val on: Boolean = true, val wifiOnly: Boolean = true)
    private val _insights = MutableStateFlow(Insights(prefs.getBoolean("insights", true), prefs.getBoolean("insights_wifi_only", true)))
    val insights: StateFlow<Insights> = _insights.asStateFlow()

    fun updateInsights(f: (Insights) -> Insights) {
        val i = f(_insights.value)
        prefs.edit().putBoolean("insights", i.on).putBoolean("insights_wifi_only", i.wifiOnly).apply()
        _insights.value = i
    }

    /** Default input gain for takes and ambient listening (the Console cards' knob starts from it). */
    private val _gain = MutableStateFlow(readGain())
    val gain: StateFlow<GainSetting> = _gain.asStateFlow()

    fun updateGain(f: (GainSetting) -> GainSetting) {
        val g = f(_gain.value).clamped()
        prefs.edit().putBoolean("gain_auto", g.auto).putFloat("gain_db", g.db).apply()
        _gain.value = readGain()
    }

    private fun readGain(): GainSetting {
        val d = GainSetting()
        return GainSetting(prefs.getBoolean("gain_auto", d.auto), prefs.getFloat("gain_db", d.db)).clamped()
    }

    fun setKeys(access: String, secret: String) {
        prefs.edit().apply {
            if (access.isBlank()) remove(KEY_ACCESS) else putString(KEY_ACCESS, crypto.encrypt(access.trim()))
            if (secret.isBlank()) remove(KEY_SECRET) else putString(KEY_SECRET, crypto.encrypt(secret.trim()))
        }.apply()
        _config.value = read()
    }

    private fun secret(key: String) = prefs.getString(key, null)?.let { runCatching { crypto.decrypt(it) }.getOrNull() }.orEmpty()

    private fun read(): RecorderConfig {
        val d = RecorderConfig()
        return d.copy(
            format = if (FlacCodecEncoder.available) "flac" else "wav",
            endpoint = prefs.getString("endpoint", "").orEmpty(),
            bucket = prefs.getString("bucket", "").orEmpty(),
            region = prefs.getString("region", d.region).orEmpty(),
            prefix = prefs.getString("prefix", d.prefix).orEmpty(),
            pathStyle = prefs.getBoolean("path_style", d.pathStyle),
            topic = prefs.getString("topic", d.topic).orEmpty().ifBlank { d.topic },
            chunkSeconds = prefs.getInt("chunk_seconds", d.chunkSeconds),
            publishMode = prefs.getString("publish_mode", d.publishMode) ?: d.publishMode,
            verifySsl = prefs.getBoolean("verify_ssl", d.verifySsl),
            queueEnabled = prefs.getBoolean("queue_enabled", d.queueEnabled),
            producer = prefs.getString("producer", d.producer).orEmpty().ifBlank { d.producer },
            threshold = if (prefs.contains("threshold")) prefs.getFloat("threshold", 0f).toDouble().round2() else null,
            crossFileThreshold = if (prefs.contains("cross_file_threshold")) prefs.getFloat("cross_file_threshold", 0f).toDouble().round2() else null,
            device = prefs.getString("device", null)?.takeIf { it.isNotBlank() },
            // Marks "keys present" without exposing them to the UI.
            accessKey = if (prefs.contains(KEY_ACCESS)) "•" else "",
            secretKey = if (prefs.contains(KEY_SECRET)) "•" else "",
        )
    }

    /** Float prefs → the 0.2 the YAML has, not 0.20000000298. */
    private fun Double.round2() = Math.round(this * 100) / 100.0

    companion object {
        private const val ALIAS = "pawn-recorder-s3"
        private const val KEY_ACCESS = "access_key"
        private const val KEY_SECRET = "secret_key"
    }
}
