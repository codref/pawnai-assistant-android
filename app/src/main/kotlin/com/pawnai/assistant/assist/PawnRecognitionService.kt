package com.pawnai.assistant.assist

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Required by the platform for an app to be offered as the default assistant. Pawn does its own
 * recognition (on-device recognizer fed by our capture), so this service declines requests.
 */
class PawnRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, callback: Callback) {
        callback.error(SpeechRecognizer.ERROR_CLIENT)
    }
    override fun onCancel(callback: Callback) {}
    override fun onStopListening(callback: Callback) {}
}
