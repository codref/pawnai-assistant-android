package com.pawnai.assistant.recorder

import java.io.File
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ChunkStatus { SAVING, UPLOADING, UPLOADED, QUEUED, FAILED, LOCAL }

data class ChunkInfo(
    val index: Int,
    val fileName: String,
    val durationSec: Double,
    val status: ChunkStatus = ChunkStatus.SAVING,
    val key: String? = null,
    val error: String? = null,
)

data class RecordingSnapshot(
    val recording: Boolean = false,
    val sessionId: String = "",
    /** The name jobs carry (`session`): the spoken name, or a generated one. */
    val label: String = "",
    val elapsedSec: Double = 0.0,
    val levelDb: Float = -90f,
    val chunks: List<ChunkInfo> = emptyList(),
    val notes: Int = 0,
    val lastError: String? = null,
    /** All jobs for the take went out (after [RecordingSession.stop]). */
    val published: Boolean = false,
    /** Every chunk is sent for transcription as it is cut (`per_chunk`): the transcript grows during the take. */
    val live: Boolean = false,
    val chunkSeconds: Int = 0,
)

/**
 * One take: PCM frames in, time-based chunks out (encoded, uploaded, announced on the queue). A port
 * of pawnai-recorder's `ChunkSession` with the same queue contract:
 *
 * - `end_of_session`: one `transcribe-diarize` with every chunk and every note when the take stops.
 * - `per_chunk`: one job per chunk (`chain_agent: false`, notes since the last job), then the last
 *   chunk again with `chain_agent: {command: session_completed}` at the end.
 * - A forced [flush] publishes its chunk at once, whatever the mode.
 * - The `session_completed` chain on the closing job is what runs the take's analysis on the server.
 *
 * Chunks are processed one at a time off the capture path, so a slow upload never drops audio.
 * Without S3 settings the chunks stay on the phone ([ChunkStatus.LOCAL]). Uploads and the queue are set
 * up independently: when the queue cannot be opened the chunks still upload, the queue is tried again
 * when a job is due, and chunks that missed their job are sent at the end of the take.
 */
class RecordingSession(
    private val config: RecorderConfig,
    label: String,
    private val outputDir: File,
    private val scope: CoroutineScope,
    private val encoder: ChunkEncoder,
    private val uploaderFactory: () -> ChunkUploader? = { if (config.hasS3()) S3ChunkUploader(config) else null },
    private val sinkFactory: suspend () -> JobSink? = { if (config.hasS3()) PawnQueueSink.open(config) else null },
    private val now: () -> Long = System::currentTimeMillis,
    /** Pause between attempts to open the queue. */
    private val queueRetryDelayMs: Long = 2_000,
) {
    private val sessionId = SessionNaming.sessionId(Date(now()))
    private val _snapshot = MutableStateFlow(
        RecordingSnapshot(
            sessionId = sessionId, label = label.ifBlank { sessionId },
            live = config.publishMode == RecorderConfig.PER_CHUNK, chunkSeconds = config.chunkSeconds,
        ),
    )
    val snapshot: StateFlow<RecordingSnapshot> = _snapshot.asStateFlow()
    val label get() = _snapshot.value.label

    private val extension = if (config.format.lowercase() == "wav") "wav" else "flac"
    private val samplesPerChunk = config.rate * config.chunkSeconds
    private var buffer = ShortArray(samplesPerChunk.coerceAtLeast(config.rate))
    private var buffered = 0
    private var samples = 0L
    private var startedAt = 0L
    /** Wall time the chunk being filled started at (notes anchor on it). */
    @Volatile private var chunkStartMs = 0L
    private var chunkIndex = 0
    private val notes = Notes()

    private class Pending(val index: Int, val pcm: ShortArray, val forced: Boolean)
    private val pending = Channel<Pending>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var uploaderSetup: Deferred<ChunkUploader?>? = null
    private var sinkSetup: Deferred<JobSink?>? = null
    private val sinkLock = Mutex()
    private var openedSink: JobSink? = null
    private var sinkError: String? = null
    private val uploaded = mutableListOf<String>()
    private val chunkOfUri = mutableMapOf<String, Int>()
    private val publishedNow = mutableSetOf<String>()
    @Volatile private var flushRequested = false

    fun start() {
        if (_snapshot.value.recording) return
        outputDir.mkdirs()
        startedAt = now()
        chunkStartMs = startedAt
        _snapshot.update { it.copy(recording = true, lastError = null) }
        // In parallel with capture; chunk processing waits for it. A short take used to end before the
        // queue was ready, so nothing was published.
        uploaderSetup = scope.async(Dispatchers.IO) {
            try {
                uploaderFactory()
            } catch (e: Exception) {
                RecorderLog.e("[$sessionId] upload setup failed", e)
                fail("Upload setup failed: ${RecorderLog.describe(e)}")
                null
            }
        }
        sinkSetup = if (!config.queueEnabled) null else scope.async(Dispatchers.IO) { openSink() }
        RecorderLog.i("[$sessionId] take '$label' started: ${config.publishMode}, ${config.chunkSeconds}s chunks, s3=${config.hasS3()}, queue=${config.queueEnabled}")
        worker = scope.launch(Dispatchers.IO) { for (p in pending) process(p) }
    }

    /** Microphone frames, in order, from one coroutine. */
    fun feed(frame: ShortArray) {
        if (!_snapshot.value.recording) return
        var off = 0
        while (off < frame.size) {
            val n = minOf(frame.size - off, buffer.size - buffered)
            System.arraycopy(frame, off, buffer, buffered, n)
            buffered += n; off += n; samples += n
            if (buffered >= samplesPerChunk) cut(forced = false)
        }
        if (flushRequested) { flushRequested = false; cut(forced = true) }
        _snapshot.update { it.copy(elapsedSec = samples.toDouble() / config.rate, levelDb = levelDb(frame)) }
    }

    /** Close the current chunk at the next frame and publish it now ("salva la registrazione"). */
    fun flush() { flushRequested = true }

    /** Add a note at the current position. */
    fun note(text: String): Note {
        val offset = samples.toDouble() / config.rate
        val n = Note.make(text.trim(), chunkStartMs, offset)
        notes.add(n)
        _snapshot.update { it.copy(notes = notes.count()) }
        return n
    }

    /** Stop, process the last chunk, publish the take's jobs. Returns the final snapshot. */
    suspend fun stop(): RecordingSnapshot {
        if (!_snapshot.value.recording) return _snapshot.value
        _snapshot.update { it.copy(recording = false) }
        withContext(Dispatchers.IO + NonCancellable) {
            cut(forced = false)
            pending.close()
            worker?.join()
            finish()
        }
        return _snapshot.value
    }

    private fun cut(forced: Boolean) {
        if (buffered <= 0) return
        chunkIndex += 1
        val pcm = buffer.copyOf(buffered)
        buffered = 0
        chunkStartMs = startedAt + samples * 1000 / config.rate
        val info = ChunkInfo(chunkIndex, SessionNaming.chunkFileName(sessionId, chunkIndex, extension), pcm.size.toDouble() / config.rate)
        _snapshot.update { it.copy(chunks = it.chunks + info) }
        pending.trySend(Pending(chunkIndex, pcm, forced))
    }

    private suspend fun process(p: Pending) {
        val file = File(outputDir, SessionNaming.chunkFileName(sessionId, p.index, extension))
        try {
            encoder.encode(file, config.rate, p.pcm)
        } catch (e: Exception) {
            chunk(p.index) { it.copy(status = ChunkStatus.FAILED, error = "encode: ${e.message}") }
            fail("Saving chunk ${p.index} failed: ${e.message}")
            return
        }
        val up = uploader()
        if (up == null) {
            chunk(p.index) { it.copy(status = ChunkStatus.LOCAL) }
            return
        }
        chunk(p.index) { it.copy(status = ChunkStatus.UPLOADING) }
        val key = ObjectKeyBuilder.build(file.name, sessionId, prefix = config.prefix)
        var error: Exception? = null
        for (attempt in 0 until 3) {
            error = try { up.upload(file, key); null } catch (e: Exception) { e }
            if (error == null) break
        }
        if (error != null) {
            RecorderLog.e("[$sessionId] upload of chunk ${p.index} failed", error)
            chunk(p.index) { it.copy(status = ChunkStatus.FAILED, error = RecorderLog.describe(error)) }
            fail("Upload of chunk ${p.index} failed: ${RecorderLog.describe(error)}")
            return
        }
        val uri = Jobs.uri(up.bucket, key)
        uploaded += uri
        chunkOfUri[uri] = p.index
        RecorderLog.i("[$sessionId] uploaded chunk ${p.index} -> $uri")
        chunk(p.index) { it.copy(status = ChunkStatus.UPLOADED, key = key) }
        if (config.queueEnabled && (p.forced || config.publishMode == RecorderConfig.PER_CHUNK)) {
            val sink = queue()
            if (sink == null) {
                // Left UPLOADED: finish() sends it with the end of the take.
                fail("Uploaded, but the queue is not ready for chunk ${p.index}: ${sinkError ?: "unknown error"}")
                return
            }
            publishChunk(sink, uri, Jobs.CHAIN_AGENT_OFF)
        }
    }

    /** One `transcribe-diarize` for one chunk, with the notes taken since the last job. */
    private suspend fun publishChunk(sink: JobSink, uri: String, chainAgent: Any): Boolean = try {
        sink.publish(Jobs.transcribeDiarize(config, label, listOf(uri), chainAgent, notes.delta()))
        publishedNow += uri
        markQueued(listOf(uri))
        true
    } catch (e: Exception) {
        RecorderLog.e("[$sessionId] publishing $uri failed", e)
        fail("Publishing ${uri.substringAfterLast('/')} failed: ${RecorderLog.describe(e)}")
        false
    }

    private suspend fun finish() {
        val up = uploader()
        var sink: JobSink? = null
        try {
            if (up == null) return
            if (uploaded.isEmpty()) {
                if (_snapshot.value.lastError == null) fail("No chunk was uploaded: nothing to transcribe")
                return
            }
            if (!config.queueEnabled) {
                RecorderLog.i("[$sessionId] queue off: ${uploaded.size} chunk(s) uploaded, no job published")
                return
            }
            sink = queue()
            if (sink == null) {
                fail("Queue not ready, the transcription job was not published: ${sinkError ?: "unknown error"}")
                return
            }
            val sent = if (config.publishMode == RecorderConfig.PER_CHUNK) {
                // Chunks that missed their job (queue down at the time) go now, then the last one closes the take.
                val last = uploaded.last()
                val missed = uploaded.filter { it !in publishedNow && it != last }
                missed.all { publishChunk(sink, it, Jobs.CHAIN_AGENT_OFF) } && publishChunk(sink, last, Jobs.CHAIN_AGENT_SESSION_COMPLETED)
            } else {
                val rest = uploaded.filter { it !in publishedNow }
                if (rest.isNotEmpty()) {
                    sink.publish(Jobs.transcribeDiarize(config, label, rest, Jobs.CHAIN_AGENT_SESSION_COMPLETED, notes.all()))
                    publishedNow += rest
                    markQueued(rest)
                }
                true
            }
            if (sent) _snapshot.update { it.copy(published = true) }
        } catch (e: Exception) {
            RecorderLog.e("[$sessionId] publishing the take failed", e)
            fail("Publishing the take failed: ${RecorderLog.describe(e)}")
        } finally {
            // Also a queue opened at start that no job needed (no upload, queue off for the take).
            runCatching { (sink ?: openedSink ?: runCatching { sinkSetup?.await() }.getOrNull())?.close() }
            runCatching { up?.close() }
            val s = _snapshot.value
            RecorderLog.i("[$sessionId] take '$label' finished: ${s.chunks.size} chunk(s), ${uploaded.size} uploaded, ${publishedNow.size} sent, published=${s.published}, error=${s.lastError}")
        }
    }

    private suspend fun uploader(): ChunkUploader? = try {
        uploaderSetup?.await()
    } catch (e: Exception) {
        null
    }

    private suspend fun openSink(): JobSink? = try {
        sinkFactory().also { if (it == null) sinkError = "queue not configured" }
    } catch (e: Exception) {
        sinkError = RecorderLog.describe(e)
        RecorderLog.e("[$sessionId] queue setup failed", e)
        null
    }

    /**
     * The queue: the one opened at start, or a new attempt (a few, spaced by [queueRetryDelayMs]) when that
     * failed. Null when the queue is off or still unreachable; [sinkError] says why.
     */
    private suspend fun queue(): JobSink? {
        if (!config.queueEnabled) return null
        val first = runCatching { sinkSetup?.await() }.getOrNull()
        return sinkLock.withLock {
            openedSink?.let { return@withLock it }
            first?.let { openedSink = it; return@withLock it }
            repeat(QUEUE_ATTEMPTS) { attempt ->
                delay(queueRetryDelayMs * (attempt + 1))
                RecorderLog.w("[$sessionId] queue not ready (${sinkError}), attempt ${attempt + 1} of $QUEUE_ATTEMPTS")
                openSink()?.let { openedSink = it; return@withLock it }
            }
            null
        }
    }

    private fun markQueued(uris: Collection<String>) {
        val indexes = uris.mapNotNull { chunkOfUri[it] }.toSet()
        _snapshot.update { s -> s.copy(chunks = s.chunks.map { c -> if (c.index in indexes) c.copy(status = ChunkStatus.QUEUED) else c }) }
    }

    private fun chunk(index: Int, f: (ChunkInfo) -> ChunkInfo) =
        _snapshot.update { s -> s.copy(chunks = s.chunks.map { if (it.index == index) f(it) else it }) }

    private fun fail(message: String) {
        RecorderLog.w("[$sessionId] $message")
        _snapshot.update { it.copy(lastError = message) }
    }

    private companion object {
        const val QUEUE_ATTEMPTS = 3
    }
}
