package com.pawnai.assistant.recorder

/** Recording, S3 and queue settings (pawnai-recorder's `RecorderSettings`, minus the UI state). */
data class RecorderConfig(
    val rate: Int = 16_000,
    val chunkSeconds: Int = 120,
    /** flac | wav */
    val format: String = "flac",
    // S3
    val endpoint: String = "",
    val bucket: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
    val region: String = "us-east-1",
    val prefix: String = "conversations",
    val pathStyle: Boolean = true,
    val verifySsl: Boolean = true,
    // Queue
    /** Publish transcription jobs (`queue.enabled`); off: chunks are only uploaded. */
    val queueEnabled: Boolean = true,
    val topic: String = "audio-chunks",
    val producer: String = "pawnai-assistant-android",
    /** end_of_session | per_chunk */
    val publishMode: String = END_OF_SESSION,
    // Diarizer overrides: null = not sent, pawn-diarize uses its own (threshold 0.7, cross-file 0.55,
    // device cuda, `COMMAND_DEFAULTS` in pawn_diarize/core/queue_listener.py).
    val threshold: Double? = null,
    val crossFileThreshold: Double? = null,
    val device: String? = null,
) {
    fun hasS3(): Boolean = bucket.isNotBlank() && endpoint.isNotBlank() && accessKey.isNotBlank() && secretKey.isNotBlank()

    fun endpointUrl(): String {
        val v = endpoint.trim()
        return if (v.isEmpty() || v.startsWith("http://", true) || v.startsWith("https://", true)) v else "http://$v"
    }

    /**
     * The config one take runs with. A [live] take publishes every chunk as it is cut (`per_chunk`) so the
     * transcript grows during the take, with chunks of [chunkSeconds] (10–300, default 30). Otherwise the
     * settings as they are, [chunkSeconds] (10–1800) overriding the chunk length when given.
     */
    fun forTake(live: Boolean, chunkSeconds: Int? = null): RecorderConfig = when {
        live -> copy(publishMode = PER_CHUNK, chunkSeconds = (chunkSeconds ?: 30).coerceIn(10, 300))
        chunkSeconds != null -> copy(chunkSeconds = chunkSeconds.coerceIn(10, 1800))
        else -> this
    }

    /** The `s3` block PawnQueue reads (`PawnQueue.fromRecorderS3`). */
    fun s3Map(): Map<String, Any?> = mapOf(
        "bucket" to bucket, "endpoint_url" to endpointUrl(), "access_key" to accessKey, "secret_key" to secretKey,
        "region" to region.ifBlank { "us-east-1" }, "prefix" to prefix, "verify_ssl" to verifySsl, "path_style" to pathStyle,
    )

    companion object {
        const val END_OF_SESSION = "end_of_session"
        const val PER_CHUNK = "per_chunk"
    }
}
