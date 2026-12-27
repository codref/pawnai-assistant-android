package com.pawnai.assistant.recorder

import dev.pawnai.queue.PawnQueue
import dev.pawnai.queue.Producer
import kotlinx.coroutines.runBlocking

/** Where recording jobs go (PawnQueue in the app, a list in tests). */
interface JobSink : AutoCloseable {
    suspend fun publish(payload: Map<String, Any?>)
    override fun close() {}
}

/**
 * `transcribe-diarize` payloads for pawn-diarize (pawnai `pawn_diarize/core/queue_listener.py`). There is no
 * separate analysis job: the take's analysis is the coworker's `session_completed`, which pawn-diarize
 * chains after transcribing the job that carries [CHAIN_AGENT_SESSION_COMPLETED].
 */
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
        put("session", session)
        put("chain_agent", chainAgent)
        // A take from the recorder (ambient candidates pass `kind: ambient` in [extra]).
        put("kind", KIND_MANUAL)
        config.threshold?.let { put("threshold", it) }
        config.crossFileThreshold?.let { put("cross_file_threshold", it) }
        config.device?.let { put("device", it) }
        if (annotations.isNotEmpty()) put("annotations", annotations)
        putAll(extra)
    }

    const val KIND_MANUAL = "manual"

    fun uri(bucket: String, key: String) = if (key.startsWith("s3://")) key else "s3://$bucket/$key"
}

/** PawnQueue producer on the recorder's S3 bucket (pawnai-sqs). */
class PawnQueueSink private constructor(private val queue: PawnQueue, private val producer: Producer, private val topic: String) : JobSink {
    override suspend fun publish(payload: Map<String, Any?>) {
        val id = producer.publish(topic, payload)
        RecorderLog.i("published ${payload["command"]} id=$id topic=$topic session=${payload["session"]} paths=${payload["audio_paths"] ?: "-"} chain_agent=${payload["chain_agent"] ?: "-"}")
    }

    override fun close() {
        runBlocking { runCatching { queue.teardown() } }
    }

    companion object {
        suspend fun open(config: RecorderConfig): PawnQueueSink {
            RecorderLog.i("opening queue topic=${config.topic} bucket=${config.bucket} endpoint=${config.endpointUrl()} producer=${config.producer}")
            val pq = PawnQueue.fromRecorderS3(config.s3Map())
            try {
                pq.setup()
                pq.createTopic(config.topic)
                val sink = PawnQueueSink(pq, pq.registerProducer(config.producer), config.topic)
                RecorderLog.i("queue ready topic=${config.topic} bucket=${config.bucket}")
                return sink
            } catch (e: Exception) {
                runCatching { pq.teardown() }
                throw e
            }
        }
    }
}
