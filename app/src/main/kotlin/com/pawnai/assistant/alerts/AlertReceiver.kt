package com.pawnai.assistant.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pawnai.assistant.pawn
import kotlinx.coroutines.launch

/** The alarm of [AlertDesk], and the buttons of its notifications. */
class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val desk = context.pawn.alerts
        val key = intent.getStringExtra(KEY).orEmpty()
        when (intent.action) {
            FIRE -> {
                // Asking the server, then speaking, take longer than onReceive may.
                val pending = goAsync()
                context.pawn.scope.launch {
                    try { desk.fire() } finally { pending.finish() }
                }
            }
            DONE -> desk.done(intent.getStringExtra(ID).orEmpty())
            SNOOZE -> desk.snooze(key, System.currentTimeMillis() + intent.getIntExtra(MINUTES, 10) * 60_000L)
            CLOSE -> desk.close(key)
        }
    }

    companion object {
        const val FIRE = "com.pawnai.assistant.alerts.FIRE"
        const val DONE = "com.pawnai.assistant.alerts.DONE"
        const val SNOOZE = "com.pawnai.assistant.alerts.SNOOZE"
        const val CLOSE = "com.pawnai.assistant.alerts.CLOSE"
        const val KEY = "key"
        const val ID = "id"
        const val MINUTES = "minutes"
    }
}
