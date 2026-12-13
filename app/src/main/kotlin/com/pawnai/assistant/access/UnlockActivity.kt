package com.pawnai.assistant.access

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import com.pawnai.assistant.PawnApp

/**
 * Invisible screen that verifies the user before full access is granted:
 * - phone locked: ask Android to dismiss the lock screen; unlocking the phone (fingerprint, face,
 *   PIN) is the proof;
 * - phone unlocked: a fingerprint/face prompt with a "Use PIN" button; a sensor lockout or error,
 *   or no strong biometric enrolled, goes straight to the screen-lock PIN/pattern/password instead.
 *   (The combined biometric-or-credential prompt is unreliable on some OEM builds: after too many
 *   failed fingers it errors out instead of offering the PIN, locking the user out.)
 * Shown over the lock screen, so it works from a pocket session too.
 */
class UnlockActivity : Activity() {
    private val access get() = (application as PawnApp).access
    private val cancel = CancellationSignal()
    private var done = false
    private var pinShown = false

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
        val bm = getSystemService(BiometricManager::class.java)
        if (bm.canAuthenticate(Authenticators.BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_SUCCESS) return pin()
        BiometricPrompt.Builder(this)
            .setTitle(TITLE)
            .setSubtitle(SUBTITLE)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Use PIN", mainExecutor) { _, _ -> pin() }
            .build()
            .authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = grant()
                override fun onAuthenticationError(code: Int, msg: CharSequence) = when {
                    pinShown -> Unit // the prompt closing behind the PIN screen
                    code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> finish(msg.toString())
                    else -> pin() // lockout, sensor trouble, timeout: the PIN still proves it's you
                }
                // onAuthenticationFailed = one wrong finger: the prompt stays up for another try.
            })
    }

    /** The phone's own screen-lock check (PIN, pattern or password), which works when the sensor doesn't. */
    @Suppress("DEPRECATION") // the credential-only BiometricPrompt is the flaky path this avoids
    private fun pin() {
        if (done || pinShown) return
        pinShown = true
        val intent = getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(TITLE, SUBTITLE)
            ?: return finish("no screen lock is set on this phone")
        runCatching { startActivityForResult(intent, REQUEST_PIN) }.onFailure { finish("PIN check unavailable") }
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_PIN) return super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) grant() else finish("cancelled")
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

    private companion object {
        const val REQUEST_PIN = 1
        const val TITLE = "Unlock Pawn"
        val SUBTITLE = "Full access to sessions and tools, until ${PhoneAccess.UNLOCK_MINUTES} minutes without use"
    }
}
