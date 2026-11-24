package com.pawnai.assistant.handsfree

import android.content.Context
import android.util.Log
import com.pawnai.assistant.sdk.HandsFreeControl

/**
 * Voice control of hands-free. Turning off only records the choice: the wake service stops itself
 * when the current session ends (stopping it mid-session would drop the process out of the
 * foreground while the session still needs the microphone).
 */
class AndroidHandsFreeControl(context: Context) : HandsFreeControl {
    private val app = context.applicationContext

    override fun isOn() = HandsFree.enabled(app) && WakeService.running

    override fun set(on: Boolean): Boolean {
        HandsFree.remember(app, on)
        if (!on) return true
        return runCatching { HandsFree.start(app) }
            .onFailure { Log.w("PawnWake", "cannot start hands-free from here", it) }
            .isSuccess
    }
}
