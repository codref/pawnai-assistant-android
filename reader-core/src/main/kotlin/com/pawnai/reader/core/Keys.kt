package com.pawnai.reader.core

import com.pawnai.assistant.sdk.PawnHttp
import com.pawnai.assistant.sdk.bool
import com.pawnai.assistant.sdk.int
import com.pawnai.assistant.sdk.str
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/** A key that never leaves the device's key store. */
interface HardwareKey {
    fun seal(plain: ByteArray): ByteArray
    /** Throws when the key is gone or the data was changed. */
    fun open(sealed: ByteArray): ByteArray
}

class WrongSecret : Exception("wrong passphrase or PIN")
/** The passphrase may be right, but this device can no longer open the vault. */
class VaultBroken(cause: Throwable) : Exception("the vault's device key is gone", cause)

/** Argon2id's cost. */
data class Cost(val memoryKb: Int, val passes: Int, val lanes: Int = 2)

internal object Crypto {
    val random = SecureRandom()
    fun bytes(n: Int) = ByteArray(n).also(random::nextBytes)

    fun argon2(secret: CharArray, salt: ByteArray, cost: Cost): ByteArray {
        val out = ByteArray(32)
        Argon2BytesGenerator().apply {
            init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withSalt(salt).withMemoryAsKB(cost.memoryKb).withIterations(cost.passes).withParallelism(cost.lanes).build(),
            )
            generateBytes(secret, out)
        }
        return out
    }

    /** iv + ciphertext + tag. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = bytes(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(aad) }
        return iv + c.doFinal(plain)
    }

    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < 28) throw GeneralSecurityException("too short")
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12)); updateAAD(aad) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    /** HKDF-SHA256 for one 32-byte key. The input is already a uniform key, so the salt is fixed. */
    fun derive(key: ByteArray, purpose: String): ByteArray {
        fun mac(k: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); doFinal(data) }
        return mac(mac("pawn-reader".toByteArray(), key), purpose.toByteArray() + 1)
    }
}

/** The vault key while the vault is open. [wipe] it when done. */
class VaultKey internal constructor(internal val raw: ByteArray) {
    val database: ByteArray get() = Crypto.derive(raw, "database")
    val files: ByteArray get() = Crypto.derive(raw, "files")
    fun wipe() = raw.fill(0)
}

/**
 * What is written on disk about the key: the vault key, sealed under the passphrase, sealed again under the
 * device's own key when there is one. Without both, the files are noise.
 */
class KeyFile private constructor(private val salt: ByteArray, private val cost: Cost, private val wrapped: ByteArray, val hardware: Boolean) {

    fun toJson(): String = JsonObject(
        mapOf(
            "v" to JsonPrimitive(1), "salt" to JsonPrimitive(b64(salt)), "m" to JsonPrimitive(cost.memoryKb), "t" to JsonPrimitive(cost.passes),
            "p" to JsonPrimitive(cost.lanes), "hw" to JsonPrimitive(hardware), "key" to JsonPrimitive(b64(wrapped)),
        ),
    ).toString()

    /** Slow on purpose. Throws [WrongSecret], or [VaultBroken] when the device key no longer works. */
    fun open(passphrase: CharArray, hw: HardwareKey?): VaultKey {
        val inner = if (!hardware) wrapped else try {
            (hw ?: throw GeneralSecurityException("no device key")).open(wrapped)
        } catch (e: Exception) {
            throw VaultBroken(e)
        }
        val k = Crypto.argon2(passphrase, salt, cost)
        return try {
            VaultKey(Crypto.open(k, inner, aad(salt, cost)))
        } catch (_: GeneralSecurityException) {
            throw WrongSecret()
        } finally {
            k.fill(0)
        }
    }

    companion object {
        /** OWASP's floor is far below this; 64 MiB is what a 4 GB e-reader can spare. */
        val DEFAULT = Cost(memoryKb = 64 * 1024, passes = 3)
        const val MIN_PASSPHRASE = 10

        /** A new vault. [hw] null: this device has no usable key store, so the passphrase is all there is. */
        fun create(passphrase: CharArray, hw: HardwareKey?, cost: Cost = DEFAULT): Pair<KeyFile, VaultKey> {
            val key = VaultKey(Crypto.bytes(32))
            return seal(key, passphrase, hw, cost) to key
        }

        /** The same vault under another passphrase. */
        fun seal(key: VaultKey, passphrase: CharArray, hw: HardwareKey?, cost: Cost = DEFAULT): KeyFile {
            require(passphrase.size >= MIN_PASSPHRASE) { "passphrase too short" }
            val salt = Crypto.bytes(16)
            val k = Crypto.argon2(passphrase, salt, cost)
            val inner = Crypto.seal(k, key.raw, aad(salt, cost))
            k.fill(0)
            return KeyFile(salt, cost, hw?.seal(inner) ?: inner, hw != null)
        }

        fun parse(text: String): KeyFile? {
            val o = PawnHttp.parse(text)
            if (o.int("v") != 1) return null
            val cost = Cost(o.int("m") ?: return null, o.int("t") ?: return null, o.int("p") ?: return null)
            if (cost.memoryKb !in 1024..1_048_576 || cost.passes !in 1..64 || cost.lanes !in 1..16) return null
            return runCatching { KeyFile(unb64(o.str("salt")!!), cost, unb64(o.str("key")!!), o.bool("hw") ?: false) }.getOrNull()
        }

        private fun aad(salt: ByteArray, c: Cost) = "pawn-reader:v1:${c.memoryKb}:${c.passes}:${c.lanes}:".toByteArray() + salt
        private fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
        private fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
    }
}

/**
 * The vault key kept in memory while locked, sealed under the PIN and a device key. Lives as long as the
 * process; never written. After [tries] wrong PINs it forgets the key, and only the passphrase opens the vault.
 */
class PinLock(pin: CharArray, key: VaultKey, private val hw: HardwareKey?, private val cost: Cost = COST, tries: Int = TRIES) {
    private val salt = Crypto.bytes(16)
    private var sealed: ByteArray? = run {
        require(problem(pin) == null) { "weak PIN" }
        val k = Crypto.argon2(pin, salt, cost)
        val inner = Crypto.seal(k, key.raw, AAD)
        k.fill(0)
        hw?.seal(inner) ?: inner
    }
    /** How many wrong PINs in a row. Setting it starts the count again. */
    var tries = tries
        @Synchronized set(n) { field = n; if (alive) left = n }
    var left = tries
        private set
    val alive: Boolean get() = sealed != null

    @Synchronized fun open(pin: CharArray): VaultKey {
        val s = sealed ?: throw WrongSecret()
        val k = Crypto.argon2(pin, salt, cost)
        try {
            val key = VaultKey(Crypto.open(k, hw?.open(s) ?: s, AAD))
            left = tries
            return key
        } catch (_: Exception) {
            if (--left <= 0) forget()
            throw WrongSecret()
        } finally {
            k.fill(0)
        }
    }

    /** The vault was opened another way: the wrong PINs before that no longer count. */
    @Synchronized fun forgive() { if (alive) left = tries }

    @Synchronized fun forget() {
        sealed?.fill(0)
        sealed = null
        left = 0
    }

    companion object {
        const val TRIES = 10
        /** What may be chosen instead. Six digits hold a million PINs, and only a running app can be tried. */
        val CHOICES = listOf(3, 5, 10, 15, 20)
        const val MIN_PIN = 6
        val COST = Cost(memoryKb = 32 * 1024, passes = 2)
        private val AAD = "pawn-reader:pin".toByteArray()

        /** Why [pin] will not do, or null. */
        fun problem(pin: CharArray): String? = when {
            pin.size < MIN_PIN || pin.any { it !in '0'..'9' } -> "Use at least $MIN_PIN digits"
            pin.toSet().size < 3 -> "Use at least 3 different digits"
            (1 until pin.size).all { pin[it] - pin[it - 1] == 1 } || (1 until pin.size).all { pin[it] - pin[it - 1] == -1 } -> "Not a sequence"
            else -> null
        }
    }
}

/** The vault key kept in memory while locked, sealed by a device key that only a registered finger releases. */
class FingerLock(key: VaultKey, seal: (ByteArray) -> ByteArray) {
    private var sealed: ByteArray? = seal(key.raw)
    val alive: Boolean get() = sealed != null

    @Synchronized fun open(unseal: (ByteArray) -> ByteArray): VaultKey {
        val s = sealed ?: throw WrongSecret()
        val raw = try { unseal(s) } catch (_: Exception) { throw WrongSecret() }
        if (raw.size != 32) throw WrongSecret()
        return VaultKey(raw)
    }

    @Synchronized fun forget() { sealed?.fill(0); sealed = null }
}
