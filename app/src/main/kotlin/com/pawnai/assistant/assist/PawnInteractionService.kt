package com.pawnai.assistant.assist

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession

/**
 * Makes Pawn selectable as the default digital assistant (Settings → Default apps → Assistant).
 * The system then opens [PawnInteractionSession] on the assist gesture / long-press home / power.
 */
class PawnInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        instance = this
    }

    override fun onShutdown() {
        if (instance === this) instance = null
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST)
    }

    companion object {
        /** Set while the system has Pawn bound as the active assistant (used by hands-free wake). */
        @Volatile var instance: PawnInteractionService? = null
            private set
    }
}
