package com.pawnai.reader.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * A key pair whose private half works once per matching finger, checked by the hardware, not by this app. A pair, not
 * one key, because sealing must not ask for a finger. It dies when a finger is added on the device: whoever knows the
 * device's lock could add theirs.
 */
object FingerKey {
    const val ALIAS = "pawn-reader-finger"
    private const val RSA = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    /** The key store does MGF1 with SHA-1 only; that is no weakness in OAEP. */
    private val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Throws when no finger is registered on the device. Slow. */
    fun make() {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_DECRYPT).setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true).build(),
            )
        }.generateKeyPair()
    }

    fun seal(plain: ByteArray): ByteArray {
        val known = store().getCertificate(ALIAS)?.publicKey ?: throw GeneralSecurityException("no key $ALIAS")
        // Taken out of the key store, which would ask for a finger here too.
        val public = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(known.encoded))
        return Cipher.getInstance(RSA).apply { init(Cipher.ENCRYPT_MODE, public, OAEP) }.doFinal(plain)
    }

    /** To be released by the sensor. Throws when the key is gone, or when the registered fingers changed. */
    fun cipher(): Cipher {
        val key = store().getKey(ALIAS, null) as? PrivateKey ?: throw GeneralSecurityException("no key $ALIAS")
        return Cipher.getInstance(RSA).apply { init(Cipher.DECRYPT_MODE, key, OAEP) }
    }

    fun delete() { runCatching { store().deleteEntry(ALIAS) } }
}
