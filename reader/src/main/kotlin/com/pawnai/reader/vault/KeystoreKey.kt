package com.pawnai.reader.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pawnai.reader.core.HardwareKey
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** An AES key made inside the Android key store. It cannot be read out, so a copy of the files is useless elsewhere. */
class KeystoreKey private constructor(private val alias: String) : HardwareKey {
    private fun key(): SecretKey = store().getKey(alias, null) as? SecretKey ?: throw GeneralSecurityException("no key $alias")

    override fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return c.iv + c.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    companion object {
        private const val AES = "AES/GCM/NoPadding"
        const val VAULT = "pawn-reader-vault"
        const val PIN = "pawn-reader-pin"

        private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        /** The key [alias], made when missing; null when this device's key store does not work. */
        fun of(alias: String): KeystoreKey? = runCatching {
            if (!store().containsAlias(alias)) {
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                    init(
                        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
                    )
                }.generateKey()
            }
            val probe = byteArrayOf(1, 2, 3)
            KeystoreKey(alias).also { check(it.open(it.seal(probe)).contentEquals(probe)) }
        }.getOrNull()

        fun existing(alias: String): KeystoreKey? = runCatching { KeystoreKey(alias).takeIf { store().containsAlias(alias) } }.getOrNull()

        fun delete() = listOf(VAULT, PIN, FingerKey.ALIAS).forEach { runCatching { store().deleteEntry(it) } }
    }
}
