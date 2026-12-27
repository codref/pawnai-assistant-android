package com.pawnai.assistant.platform

import android.media.AudioAttributes
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.TimerEvent
import com.pawnai.assistant.session.AssistantService
import com.pawnai.assistant.voice.VoiceOutput
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Speaks when a timer fires and opens a short voice session so the user can dismiss with
 * "stop" / "basta" / "silenzia il timer". If a session is already running, announces into it.
 */
object TimerAlerts {
    private const val TAG = "TimerAlerts"
    private const val SPEAK_MAX_MS = 15_000L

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
        if (app.session.running) {
            app.session.announce(say, lang)
            return
        }
        speakIdle(app, say, lang)
        // Open a follow-up listen window so "stop" / timer.dismiss can silence it.
        runCatching { AssistantService.start(app, lang) }
            .onFailure { Log.w(TAG, "could not start listen session after timer fire", it) }
    }

    private suspend fun speakIdle(app: AppContainer, text: String, lang: Lang) {
        val out = VoiceOutput(
            app.voices, app.voiceSettings,
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        try {
            withTimeoutOrNull(SPEAK_MAX_MS) { out.enqueue(text, lang).await() }
        } finally {
            out.shutdown()
        }
    }
}
