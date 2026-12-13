package com.pawnai.assistant.handsfree

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The user's hands-free preference (manual opt-in: it costs ~20 mA, see SPIKE-RESULTS). */
object HandsFree {
    private const val PREFS = "pawn"
    private const val KEY = "hands_free"
    private const val KEY_STAGE = "hands_free_stage"

    private val _stage = MutableStateFlow(true)
    /** Centre the presence core on the console while hands-free is on (or a session runs). */
    val stage: StateFlow<Boolean> = _stage

    fun loadStage(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_STAGE, true).also { _stage.value = it }

    fun setStage(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_STAGE, on).apply()
        _stage.value = on
    }

    private val _on = MutableStateFlow(false)
    /** The preference as a flow, so the console switch follows voice commands ("hands-free off"). */
    val on: StateFlow<Boolean> = _on

    fun enabled(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false).also { _on.value = it }

    fun set(context: Context, on: Boolean) {
        remember(context, on)
        if (on) start(context) else stop(context)
    }

    fun remember(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        _on.value = on
    }

    /**
     * Must be called while the app is visible: Android only lets a microphone foreground service
     * start from the foreground (and never at boot), so after a reboot or a MIUI kill the user
     * opens the app once and it comes back.
     */
    fun start(context: Context) = context.startForegroundService(Intent(context, WakeService::class.java))

    fun stop(context: Context) = context.startService(Intent(context, WakeService::class.java).setAction(WakeService.ACTION_STOP))
}
