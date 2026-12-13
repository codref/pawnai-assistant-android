package com.pawnai.assistant.access

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.ui.Pawn
import com.pawnai.assistant.ui.PawnTheme
import kotlinx.coroutines.delay
import java.lang.ref.WeakReference

/**
 * Shows exactly what Pawn is about to do (recipient + full SMS text) over the lock screen, with
 * Send / Don't send. "Send" still needs proof it is the owner: unlocking the phone when it is locked,
 * otherwise a BiometricPrompt (strong biometric or the screen-lock credential), as [UnlockActivity].
 */
class ActionConfirmActivity : ComponentActivity() {
    private var id = ""
    private var request: ActionConfirmations.Request? = null
    private val cancel = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        val req = ActionConfirmations.get(id)
        if (req == null || req.answer.isCompleted || System.currentTimeMillis() >= req.deadlineMs) { finish(); return }
        request = req
        current = WeakReference(this)
        setContent {
            PawnTheme {
                var left by remember { mutableLongStateOf(req.deadlineMs - System.currentTimeMillis()) }
                LaunchedEffect(Unit) {
                    while (left > 0) { delay(500); left = req.deadlineMs - System.currentTimeMillis() }
                    answer(false)
                }
                Column(
                    Modifier.fillMaxSize().background(Pawn.Void).verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("PAWN WANTS TO ACT", color = Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, letterSpacing = 3.sp, fontSize = 12.sp)
                    Text(req.title, color = Pawn.Text, fontSize = 22.sp)
                    Text(req.subject, color = Pawn.Cyan, fontFamily = com.pawnai.assistant.ui.PawnMono)
                    Text(
                        req.body, color = Pawn.Text, fontSize = 16.sp,
                        modifier = Modifier.fillMaxWidth()
                            .background(Pawn.Panel, CutCornerShape(topEnd = 12.dp))
                            .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 12.dp))
                            .padding(14.dp),
                    )
                    Text("Expires in ${(left / 1000).coerceAtLeast(0)} s", color = Pawn.Muted, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = ::verify) { Text(req.confirmLabel) }
                        OutlinedButton(onClick = { answer(false) }) { Text("Don't send") }
                    }
                }
            }
        }
    }

    private fun verify() {
        val req = request ?: return
        val km = getSystemService(KeyguardManager::class.java)
        when {
            !km.isDeviceSecure -> answer(false) // no screen lock: nothing proves it is the owner
            km.isKeyguardLocked -> km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = answer(true)
                override fun onDismissCancelled() {} // stay on the screen; the user may try again or deny
                override fun onDismissError() = answer(false)
            })
            else -> BiometricPrompt.Builder(this)
                .setTitle(req.title)
                .setSubtitle(req.subject)
                .setDescription(req.body.take(300))
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answer(true)
                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) answer(false)
                    }
                })
        }
    }

    private fun answer(yes: Boolean) {
        request?.answer?.complete(yes && System.currentTimeMillis() < (request?.deadlineMs ?: 0))
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        cancel.cancel()
        request?.answer?.complete(false) // closed without an answer = no
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ID = "action_id"
        private var current: WeakReference<ActionConfirmActivity>? = null

        /** The request ended (timeout): close its screen if it is still up. */
        internal fun closeStale(id: String) {
            current?.get()?.let { a -> if (a.id == id) a.runOnUiThread { a.finish() } }
        }
    }
}
