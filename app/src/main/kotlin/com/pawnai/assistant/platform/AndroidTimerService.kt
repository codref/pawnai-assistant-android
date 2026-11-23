package com.pawnai.assistant.platform

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.pawnai.assistant.sdk.TimerService

/** Delegates timers to the system Clock app: reliable across Doze and reboots. */
class AndroidTimerService(private val context: Context) : TimerService {
    override suspend fun startTimer(seconds: Int, label: String): Boolean {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) return false
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
