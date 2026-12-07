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

/** An ambient candidate as skills see it. */
data class AmbientCandidateInfo(val id: String, val state: String, val label: String?)

/** Ambient recording: always-on listening that keeps only real conversations. */
interface AmbientControl {
    val enabled: Boolean
    /** Throws [RecorderException] (NO_MIC when the microphone service cannot start). */
    suspend fun setEnabled(on: Boolean)
    /** The open candidate, if any. */
    fun current(): AmbientCandidateInfo?
    /** Newest first. */
    fun candidates(): List<AmbientCandidateInfo>
    /** Throws [IllegalStateException] when it was already published. */
    fun discard(id: String)
    /** Close the open conversation, keep it and upload it; null when nothing is open. */
    fun cut(): AmbientCandidateInfo?
}
