package com.pawnai.assistant.platform

import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.TimerEvent
import com.pawnai.assistant.session.AssistantService
import kotlinx.coroutines.launch

/**
 * Speaks when a timer fires and opens a short voice session so the user can dismiss with
 * "stop" / "basta" / "silenzia il timer". If a session is already running, announces into it.
 */
object TimerAlerts {
    private const val TAG = "TimerAlerts"

    fun start(app: AppContainer) {
        app.scope.launch {
            app.timers.events.collect { e ->
                when (e) {
                    is TimerEvent.Fired -> onFired(app, e)
                    is TimerEvent.Dismissed -> Log.i(TAG, "dismissed ${e.id}")
                }
            }
        }
    }

    private suspend fun onFired(app: AppContainer, e: TimerEvent.Fired) {
        val lang = app.language.prior()
        val say = if (lang.canonical == Lang.IT) {
            "Timer ${e.timer.label} terminato."
        } else {
            "${e.timer.label} finished."
        }
        Log.i(TAG, "fired ${e.timer.id}: $say")
        val talking = app.session.running
        app.sayAloud(say, lang)
        if (talking) return
        // Open a follow-up listen window so "stop" / timer.dismiss can silence it.
        runCatching { AssistantService.start(app, lang) }
            .onFailure { Log.w(TAG, "could not start listen session after timer fire", it) }
    }
}
