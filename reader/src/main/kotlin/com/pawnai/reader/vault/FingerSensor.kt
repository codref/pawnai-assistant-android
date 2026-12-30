@file:Suppress("DEPRECATION") // BiometricPrompt draws the system's own animated dialog; on paper the lock screen draws itself.

package com.pawnai.reader.vault

import android.content.Context
import android.os.CancellationSignal
import androidx.core.hardware.fingerprint.FingerprintManagerCompat
import javax.crypto.Cipher

/** The device's fingerprint sensor, if it has one. Through AndroidX: the newest SDK no longer shows the class it wraps. */
class FingerSensor(context: Context) {
    interface On {
        fun match(cipher: Cipher)
        /** Not recognised, or not readable: [hint] says why when the sensor knows. */
        fun miss(hint: String)
        /** The sensor stopped by itself. [blocked]: too many misses, the device itself refuses for a while. */
        fun stopped(blocked: Boolean, canceled: Boolean)
    }

    private val manager = FingerprintManagerCompat.from(context)

    val present: Boolean get() = runCatching { manager.isHardwareDetected }.getOrDefault(false)
    /** A finger is registered on the device. Only the device's own settings can do that. */
    val enrolled: Boolean get() = runCatching { manager.hasEnrolledFingerprints() }.getOrDefault(false)

    /** Listens until a match, a stop, or the returned signal is cancelled. Null when the sensor refuses. */
    fun listen(cipher: Cipher, on: On): CancellationSignal? {
        val stop = CancellationSignal()
        val calls = object : FingerCalls() {
            override fun onAuthenticationSucceeded(r: FingerprintManagerCompat.AuthenticationResult) {
                if (!stop.isCanceled) r.cryptoObject?.cipher?.let(on::match) ?: on.stopped(blocked = false, canceled = false)
            }
            override fun onAuthenticationFailed() { if (!stop.isCanceled) on.miss("") }
            override fun help(code: Int, text: String) {
                // Vendor codes report a finger coming and going, not a bad reading.
                if (!stop.isCanceled && code in 1 until VENDOR) on.miss(text)
            }
            override fun error(code: Int) {
                if (stop.isCanceled) return
                on.stopped(
                    code == LOCKOUT || code == LOCKOUT_PERMANENT,
                    code == CANCELED || code == TIMEOUT,
                )
            }
        }
        return runCatching { manager.authenticate(FingerprintManagerCompat.CryptoObject(cipher), 0, stop, calls, null); stop }.getOrNull()
    }

    /** FingerprintManager's own numbers. */
    private companion object {
        const val VENDOR = 1000
        const val TIMEOUT = 3
        const val CANCELED = 5
        const val LOCKOUT = 7
        const val LOCKOUT_PERMANENT = 9
    }
}
