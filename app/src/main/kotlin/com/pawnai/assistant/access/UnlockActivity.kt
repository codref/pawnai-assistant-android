package com.pawnai.assistant.access

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import com.pawnai.assistant.PawnApp

/**
 * Invisible screen that verifies the user before full access is granted:
 * - phone locked: ask Android to dismiss the lock screen; unlocking the phone (fingerprint, face,
 *   PIN) is the proof;
 * - phone unlocked: a BiometricPrompt (strong biometric or the screen-lock credential).
 * Shown over the lock screen, so it works from a pocket session too.
 */
class UnlockActivity : Activity() {
    private val access get() = (application as PawnApp).access
    private val cancel = CancellationSignal()
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val km = getSystemService(KeyguardManager::class.java)
        when {
            !km.isDeviceSecure -> finish("no screen lock is set on this phone")
            km.isKeyguardLocked -> km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = grant()
                override fun onDismissCancelled() = finish("cancelled")
                override fun onDismissError() = finish("lock screen error")
            })
            else -> prompt()
        }
    }

    private fun prompt() {
        BiometricPrompt.Builder(this)
            .setTitle("Unlock Pawn")
            .setSubtitle("Full access to sessions and tools for ${PhoneAccess.UNLOCK_MINUTES} minutes")
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            .build()
            .authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = grant()
                override fun onAuthenticationError(code: Int, msg: CharSequence) = finish(msg.toString())
                // onAuthenticationFailed = one wrong finger: the prompt stays up for another try.
            })
    }

    private fun grant() {
        if (done) return
        done = true
        access.granted()
        finish()
    }

    private fun finish(reason: String) {
        if (done) return
        done = true
        access.denied(reason)
        finish()
    }

    override fun onDestroy() {
        if (!done) { done = true; cancel.cancel(); access.denied("closed") }
        super.onDestroy()
    }
}
