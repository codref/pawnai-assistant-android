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
    val topic: String = "audio-chunks",
    val producer: String = "pawnai-assistant-android",
    /** end_of_session | per_chunk */
    val publishMode: String = END_OF_SESSION,
    val threshold: Double = 0.2,
    val crossFileThreshold: Double = 0.2,
    val device: String = "cpu",
    val analyze: Boolean = true,
    val analyzeMode: String = "summary",
    val analyzeModel: String = "gpt-4o",
    val syncSiyuan: Boolean = false,
) {
    fun hasS3(): Boolean = bucket.isNotBlank() && endpoint.isNotBlank() && accessKey.isNotBlank() && secretKey.isNotBlank()

    fun endpointUrl(): String {
        val v = endpoint.trim()
        return if (v.isEmpty() || v.startsWith("http://", true) || v.startsWith("https://", true)) v else "http://$v"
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
