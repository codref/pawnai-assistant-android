package com.pawnai.assistant.platform

import android.media.AudioAttributes
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.voice.VoiceOutput
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One line from Pawn outside a conversation, through the user's voices on the assistant audio path;
 * returns once it was heard. A running session says it itself.
 */
suspend fun AppContainer.sayAloud(text: String, lang: Lang, maxMs: Long = 15_000) {
    if (session.running) { session.announce(text, lang); return }
    val out = VoiceOutput(
        voices, voiceSettings,
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build(),
    )
    try {
        withTimeoutOrNull(maxMs) { out.enqueue(text, lang).await() }
    } finally {
        out.shutdown()
    }
}
