package com.pawnai.assistant.sdk

import kotlinx.coroutines.flow.StateFlow

data class RecorderStatus(
    val recording: Boolean = false,
    val label: String = "",
    val elapsedSec: Double = 0.0,
    val chunks: Int = 0,
    val uploaded: Int = 0,
    val notes: Int = 0,
    val lastError: String? = null,
)

class RecorderException(val reason: Reason, message: String = reason.name) : Exception(message) {
    enum class Reason { ALREADY_RECORDING, NOT_RECORDING, NOT_CONFIGURED, NO_MIC, FAILED }
}

/** Session recording (the app's recorder: chunks to S3, transcription jobs on PawnQueue). */
interface RecorderControl {
    val status: StateFlow<RecorderStatus>
    /** [name] = the session label ("standup"); null = a generated one. */
    suspend fun start(name: String?): RecorderStatus
    suspend fun stop(): RecorderStatus
    suspend fun flush()
    suspend fun note(text: String)
}
