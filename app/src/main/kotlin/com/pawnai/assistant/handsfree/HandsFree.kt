package com.pawnai.assistant.handsfree

import android.content.Context
import android.content.Intent

/** The user's hands-free preference (manual opt-in: it costs ~20 mA, see SPIKE-RESULTS). */
object HandsFree {
    private const val PREFS = "pawn"
    private const val KEY = "hands_free"

    fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun set(context: Context, on: Boolean) {
        remember(context, on)
        if (on) start(context) else stop(context)
    }

    fun remember(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /**
     * Must be called while the app is visible: Android only lets a microphone foreground service
     * start from the foreground (and never at boot), so after a reboot or a MIUI kill the user
     * opens the app once and it comes back.
     */
    fun start(context: Context) = context.startForegroundService(Intent(context, WakeService::class.java))

    fun stop(context: Context) = context.startService(Intent(context, WakeService::class.java).setAction(WakeService.ACTION_STOP))
}
