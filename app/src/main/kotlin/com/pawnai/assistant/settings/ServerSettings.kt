package com.pawnai.assistant.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.pawnai.assistant.skills.pawn.PawnServerSettings
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * pawn-server URL and Bearer token. The token is encrypted with an AES-GCM key that lives in the
 * Android Keystore (never leaves secure hardware); only the ciphertext is stored in preferences.
 */
class ServerSettings(context: Context) : PawnServerSettings {
    private val prefs = context.applicationContext.getSharedPreferences("server", Context.MODE_PRIVATE)

    override val url: String get() = prefs.getString(KEY_URL, "").orEmpty()
    override val token: String get() = prefs.getString(KEY_TOKEN, null)?.let { runCatching { decrypt(it) }.getOrNull() }.orEmpty()
    val hasToken get() = prefs.contains(KEY_TOKEN)
    private val bridgePrefs = context.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    /** The phone bridge registration doubles as this assistant's identity (hand-off, presence). */
    override val deviceId: String get() = bridgePrefs.getString("device_id", "").orEmpty()
    private val brainPrefs = context.applicationContext.getSharedPreferences(com.pawnai.assistant.llm.BrainSettings.PREFS, Context.MODE_PRIVATE)
    /** Settings → Brain → Pawn model; empty = the server's voice model. */
    override val model: String get() = brainPrefs.getString(com.pawnai.assistant.llm.BrainSettings.KEY_MODEL, "").orEmpty()

    fun save(url: String, token: String?) {
        prefs.edit().apply {
            putString(KEY_URL, url.trim().trimEnd('/'))
            when {
                token == null -> {} // keep the stored one
                token.isBlank() -> remove(KEY_TOKEN)
                else -> putString(KEY_TOKEN, encrypt(token.trim()))
            }
        }.apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val all = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12)) }
        return String(c.doFinal(all, 12, all.size - 12))
    }

    companion object {
        private const val ALIAS = "pawn-server-token"
        private const val KEY_URL = "url"
        private const val KEY_TOKEN = "token"
    }
}
