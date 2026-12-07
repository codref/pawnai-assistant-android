package com.pawnai.assistant.recorder

import dev.pawnai.queue.PawnQueue
import dev.pawnai.queue.Producer

/** Where recording jobs go (PawnQueue in the app, a list in tests). */
interface JobSink : AutoCloseable {
    suspend fun publish(payload: Map<String, Any?>)
    override fun close() {}
}

/** pawnai-recorder's queue payloads (`core/jobs.py`). */
object Jobs {
    /** Intermediate per-chunk jobs: no coworker item extraction after every chunk. */
    val CHAIN_AGENT_OFF: Any = false
    /** Once, when the take stops. */
    val CHAIN_AGENT_SESSION_COMPLETED: Any = mapOf("command" to "session_completed")

    fun transcribeDiarize(
        config: RecorderConfig,
        session: String,
        uris: List<String>,
        chainAgent: Any,
        annotations: List<Map<String, Any>> = emptyList(),
        extra: Map<String, Any> = emptyMap(),
    ): Map<String, Any?> = buildMap {
        put("command", "transcribe-diarize")
        put("audio_paths", uris)
        put("threshold", config.threshold)
        put("cross_file_threshold", config.crossFileThreshold)
        put("session", session)
        put("device", config.device)
        put("chain_agent", chainAgent)
        if (annotations.isNotEmpty()) put("annotations", annotations)
        putAll(extra)
    }

    fun analyze(config: RecorderConfig, session: String) =
        mapOf("command" to "analyze", "session" to session, "mode" to config.analyzeMode, "model" to config.analyzeModel)

    fun syncSiyuan(session: String) = mapOf("command" to "sync-siyuan", "session" to session)

    fun uri(bucket: String, key: String) = if (key.startsWith("s3://")) key else "s3://$bucket/$key"
}

/** PawnQueue producer on the recorder's S3 bucket (pawnai-sqs). */
class PawnQueueSink private constructor(private val queue: PawnQueue, private val producer: Producer, private val topic: String) : JobSink {
    override suspend fun publish(payload: Map<String, Any?>) {
        producer.publish(topic, payload)
    }

    override fun close() {
        kotlinx.coroutines.runBlocking { runCatching { queue.teardown() } }
    }

    companion object {
        suspend fun open(config: RecorderConfig): PawnQueueSink {
            val pq = PawnQueue.fromRecorderS3(config.s3Map())
            pq.setup()
            pq.createTopic(config.topic)
            return PawnQueueSink(pq, pq.registerProducer(config.producer), config.topic)
        }
    }
}
