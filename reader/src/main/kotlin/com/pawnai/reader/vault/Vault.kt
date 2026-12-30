package com.pawnai.reader.vault

import android.content.Context
import com.pawnai.reader.core.FingerLock
import com.pawnai.reader.core.KeyFile
import com.pawnai.reader.core.PinLock
import com.pawnai.reader.core.Store
import com.pawnai.reader.core.VaultFiles
import com.pawnai.reader.core.VaultKey
import com.pawnai.reader.core.WrongSecret
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.crypto.Cipher

/** What is reachable while the vault is open. */
class Opened internal constructor(internal val key: VaultKey, internal val db: CipherDb, val store: Store, val files: VaultFiles)

/**
 * The encrypted vault: closed (passphrase), locked (PIN or finger, key sealed in memory) or open. All calls that take a
 * secret are slow on purpose: not on the main thread.
 */
class Vault(context: Context) {
    private val dir = File(context.filesDir, "vault")
    private val keyFile = File(dir, "key.json")
    private var pin: PinLock? = null
    private var finger: FingerLock? = null

    @Volatile var opened: Opened? = null
        private set

    val exists: Boolean get() = keyFile.exists()
    /** Locked, and the PIN is enough. */
    val pinWorks: Boolean get() = pin?.alive == true
    val pinTries: Int get() = pin?.left ?: 0
    /** Wrong PINs before only the passphrase helps. */
    var tries = PinLock.TRIES
        @Synchronized set(n) { if (field != n) { field = n; pin?.tries = n } }
    /** Locked, and a registered finger is enough. */
    val fingerWorks: Boolean get() = pinWorks && finger?.alive == true
    /** The fingers on the device changed, so the finger lock was taken off. Read once. */
    var fingerLost = false
    /** False when only the passphrase protects the files (no usable key store). */
    val hardware: Boolean get() = runCatching { KeyFile.parse(keyFile.readText())!!.hardware }.getOrDefault(false)

    @Synchronized fun create(passphrase: CharArray, pinCode: CharArray) {
        check(!exists) { "there is a vault already" }
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("no room for the vault")
        val (file, key) = KeyFile.create(passphrase, KeystoreKey.of(KeystoreKey.VAULT))
        open(key)
        opened!!.store.setMeta(PIN, String(pinCode))
        save(file)
        pin = PinLock(pinCode, key, KeystoreKey.of(KeystoreKey.PIN), tries = tries)
    }

    @Synchronized fun unlock(passphrase: CharArray) {
        if (opened != null) return
        val file = KeyFile.parse(keyFile.readText()) ?: throw IOException("the key file is damaged")
        val key = file.open(passphrase, KeystoreKey.existing(KeystoreKey.VAULT))
        open(key)
        val code = opened!!.store.meta(PIN)
        pin?.forget()
        if (code.isNotEmpty()) pin = PinLock(code.toCharArray(), key, KeystoreKey.of(KeystoreKey.PIN), tries = tries)
        armFinger()
    }

    @Synchronized fun unlockWithPin(code: CharArray) {
        if (opened != null) return
        val p = pin ?: return
        val key = try { p.open(code) } catch (e: WrongSecret) { if (!p.alive) finger?.forget(); throw e }
        open(key)
        armFinger()
    }

    /** What the sensor has to release; null when the finger no longer opens anything. */
    @Synchronized fun fingerCipher(): Cipher? = if (!fingerWorks) null else
        try { FingerKey.cipher() } catch (_: Exception) { finger?.forget(); null }

    @Synchronized fun unlockWithFinger(released: Cipher) {
        if (opened != null) return
        open((finger ?: throw WrongSecret()).open(released::doFinal))
        pin?.forgive()
    }

    /** True while the vault is set to open with a finger. Slow when it is turned on. */
    @Synchronized fun useFinger(on: Boolean): Boolean {
        val o = opened ?: return false
        finger?.forget()
        finger = null
        FingerKey.delete()
        val ok = on && runCatching { FingerKey.make(); FingerKey.cipher(); finger = FingerLock(o.key, FingerKey::seal) }.isSuccess
        if (on && !ok) FingerKey.delete()
        o.store.setMeta(FINGER, if (ok) "on" else "")
        return ok
    }

    /**
     * Seals the key for the finger again, but never under a new finger key: when the fingers on the device changed,
     * the owner has to turn it on again.
     */
    private fun armFinger() {
        val o = opened ?: return
        if (o.store.meta(FINGER) != "on" || finger?.alive == true) return
        if (runCatching { FingerKey.cipher(); finger = FingerLock(o.key, FingerKey::seal) }.isFailure) {
            useFinger(false)
            fingerLost = true
        }
    }

    @Synchronized fun lock() {
        val o = opened ?: return
        opened = null
        runCatching { o.db.close() }
        o.key.wipe()
    }

    @Synchronized fun changePin(code: CharArray) {
        val o = opened ?: return
        val next = PinLock(code, o.key, KeystoreKey.of(KeystoreKey.PIN), tries = tries)
        o.store.setMeta(PIN, String(code))
        pin?.forget()
        pin = next
    }

    @Synchronized fun changePassphrase(old: CharArray, new: CharArray) {
        val o = opened ?: return
        KeyFile.parse(keyFile.readText())!!.open(old, KeystoreKey.existing(KeystoreKey.VAULT)).wipe()
        save(KeyFile.seal(o.key, new, KeystoreKey.of(KeystoreKey.VAULT)))
    }

    /** Everything goes: files, database, keys. */
    @Synchronized fun wipe() {
        lock()
        pin?.forget()
        pin = null
        finger?.forget()
        finger = null
        KeystoreKey.delete()
        dir.deleteRecursively()
    }

    private fun open(key: VaultKey) {
        val db = CipherDb(File(dir, "vault.db"), key.database)
        val store = Store(db) { Instant.now().truncatedTo(ChronoUnit.MILLIS).toString() }
        val files = VaultFiles(File(dir, "files"), key.files)
        files.sweep(store.allFiles())
        opened = Opened(key, db, store, files)
    }

    /** Replaced in one step: a crash leaves the old key file or the new one, never half of one. */
    private fun save(file: KeyFile) {
        val next = File(dir, "key.json.new")
        next.outputStream().use { it.write(file.toJson().toByteArray()); it.fd.sync() }
        if (!next.renameTo(keyFile)) throw IOException("could not save the key file")
    }

    private companion object {
        /** Inside the encrypted database, so that unlocking with the passphrase arms the PIN again. */
        const val PIN = "pin"
        const val FINGER = "finger"
    }
}
