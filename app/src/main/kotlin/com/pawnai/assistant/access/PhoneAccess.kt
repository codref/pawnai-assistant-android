package com.pawnai.assistant.access

import android.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pawnai.assistant.skills.pawn.PawnAccess
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where full access stands, for the UI. */
sealed interface AccessState {
    data object Locked : AccessState
    data object Pending : AccessState
    data class Unlocked(val untilMillis: Long) : AccessState
}

/** What the session should say when an unlock attempt ends. */
sealed interface AccessEvent {
    data object Granted : AccessEvent
    data class Denied(val reason: String) : AccessEvent
}

/**
 * Full access to the pawn agent, granted only after the phone verifies the user (fingerprint, face or
 * the screen lock, see [UnlockActivity]) and held in memory until [UNLOCK_MINUTES] pass without use:
 * every turn ([touch]) pushes the expiry back. A restart, "blocca le sessioni", the server's lock
 * control, "nuova conversazione" / "continua qui" or the idle timeout lock it again. Ending a
 * conversation or a headset session does not.
 */
class PhoneAccess(context: Context) : PawnAccess {
    private val app = context.applicationContext
    private val _state = MutableStateFlow<AccessState>(AccessState.Locked)
    val state: StateFlow<AccessState> = _state.asStateFlow()
    private val _events = MutableSharedFlow<AccessEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AccessEvent> = _events

    override val unlocked: Boolean
        get() {
            val s = _state.value
            if (s is AccessState.Unlocked && System.currentTimeMillis() >= s.untilMillis) {
                Log.i(TAG, "full access expired")
                _state.value = AccessState.Locked
            }
            return _state.value is AccessState.Unlocked
        }

    override fun touch() {
        if (!unlocked) return // also expires a stale grant instead of reviving it
        val s = _state.value as? AccessState.Unlocked ?: return
        val until = System.currentTimeMillis() + IDLE_MS
        if (until > s.untilMillis) _state.value = AccessState.Unlocked(until)
    }

    override fun requestUnlock() {
        if (unlocked) return
        _state.value = AccessState.Pending
        Log.i(TAG, "unlock requested")
        val intent = Intent(app, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // Straight to the prompt when Android lets us (app or overlay on screen); otherwise, and as a
        // backstop, a notification that opens it (full screen when the phone is locked).
        runCatching { app.startActivity(intent) }.onFailure { Log.w(TAG, "direct start refused: $it") }
        notifyPrompt(intent)
    }

    override fun lock() {
        if (_state.value !is AccessState.Locked) Log.i(TAG, "full access locked")
        _state.value = AccessState.Locked
        cancelPrompt()
    }

    /** Called by [UnlockActivity]. */
    internal fun granted() {
        cancelPrompt()
        _state.value = AccessState.Unlocked(System.currentTimeMillis() + IDLE_MS)
        Log.i(TAG, "full access granted until $UNLOCK_MINUTES min idle")
        _events.tryEmit(AccessEvent.Granted)
    }

    internal fun denied(reason: String) {
        cancelPrompt()
        if (_state.value is AccessState.Pending) _state.value = AccessState.Locked
        Log.i(TAG, "unlock denied: $reason")
        _events.tryEmit(AccessEvent.Denied(reason))
    }

    private fun notifyPrompt(intent: Intent) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Unlock requests", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(app, 7, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_lock_lock)
            .setContentTitle("Unlock Pawn's full access")
            .setContentText("Tap to confirm with your fingerprint, face or screen lock.")
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setCategory(Notification.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    private fun cancelPrompt() = app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)

    companion object {
        /** Full access closes after this many minutes without a turn. */
        const val UNLOCK_MINUTES = 15
        private const val IDLE_MS = UNLOCK_MINUTES * 60_000L
        private const val TAG = "PawnAccess"
        private const val CHANNEL = "unlock"
        private const val NOTIFICATION_ID = 9 // 7 is hands-free
    }
}
