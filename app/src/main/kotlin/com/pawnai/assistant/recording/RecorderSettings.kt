package com.pawnai.assistant.recording

import android.content.Context
import com.pawnai.assistant.bridge.KeystoreCrypto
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
            .putBoolean("analyze", c.analyze).putBoolean("sync_siyuan", c.syncSiyuan)
            .apply()
        _config.value = read()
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
            analyze = prefs.getBoolean("analyze", d.analyze),
            syncSiyuan = prefs.getBoolean("sync_siyuan", d.syncSiyuan),
            // Marks "keys present" without exposing them to the UI.
            accessKey = if (prefs.contains(KEY_ACCESS)) "•" else "",
            secretKey = if (prefs.contains(KEY_SECRET)) "•" else "",
        )
    }

    companion object {
        private const val ALIAS = "pawn-recorder-s3"
        private const val KEY_ACCESS = "access_key"
        private const val KEY_SECRET = "secret_key"
    }
}
