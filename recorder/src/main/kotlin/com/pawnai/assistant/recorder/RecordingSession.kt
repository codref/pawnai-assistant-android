package com.pawnai.assistant.recorder

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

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
)

/**
 * One take: PCM frames in, time-based chunks out (encoded, uploaded, announced on the queue). A port
 * of pawnai-recorder's `ChunkSession` with the same queue contract:
 *
 * - `end_of_session`: one `transcribe-diarize` with every chunk and every note when the take stops.
 * - `per_chunk`: one job per chunk (`chain_agent: false`, notes since the last job), then the last
 *   chunk again with `chain_agent: {command: session_completed}` at the end.
 * - A forced [flush] publishes its chunk at once, whatever the mode.
 * - Then `analyze` / `sync-siyuan` when enabled.
 *
 * Chunks are processed one at a time off the capture path, so a slow upload never drops audio.
 * Without S3 settings the chunks stay on the phone ([ChunkStatus.LOCAL]).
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
) {
    private val sessionId = SessionNaming.sessionId(Date(now()))
    private val _snapshot = MutableStateFlow(RecordingSnapshot(sessionId = sessionId, label = label.ifBlank { sessionId }))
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
    private var worker: kotlinx.coroutines.Job? = null
    private var setup: Deferred<Pair<ChunkUploader?, JobSink?>>? = null
    private val uploaded = mutableListOf<String>()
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
        setup = scope.async(Dispatchers.IO) {
            val up = runCatching { uploaderFactory() }.onFailure { fail("Upload setup failed: ${it.message}") }.getOrNull()
            val sink = if (up == null) null else runCatching { sinkFactory() }.onFailure { fail("Queue setup failed: ${it.message}") }.getOrNull()
            up to sink
        }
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
        val (up, sink) = ready()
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
            chunk(p.index) { it.copy(status = ChunkStatus.FAILED, error = error.message) }
            fail("Upload of chunk ${p.index} failed: ${error.message}")
            return
        }
        val uri = Jobs.uri(up.bucket, key)
        uploaded += uri
        chunk(p.index) { it.copy(status = ChunkStatus.UPLOADED, key = key) }
        if (p.forced || config.publishMode == RecorderConfig.PER_CHUNK) {
            if (sink == null) { fail("Uploaded, but the queue is not ready for chunk ${p.index}"); return }
            try {
                sink.publish(Jobs.transcribeDiarize(config, label, listOf(uri), Jobs.CHAIN_AGENT_OFF, notes.delta()))
                publishedNow += uri
                chunk(p.index) { it.copy(status = ChunkStatus.QUEUED) }
            } catch (e: Exception) {
                fail("Publishing chunk ${p.index} failed: ${e.message}")
            }
        }
    }

    private suspend fun finish() {
        val (up, sink) = ready()
        try {
            if (up == null) return
            if (sink == null) {
                if (uploaded.isNotEmpty()) fail("Queue not ready: the transcription job was not published")
                return
            }
            if (config.publishMode == RecorderConfig.PER_CHUNK) {
                uploaded.lastOrNull()?.let { last ->
                    sink.publish(Jobs.transcribeDiarize(config, label, listOf(last), Jobs.CHAIN_AGENT_SESSION_COMPLETED, notes.delta()))
                }
            } else {
                val rest = uploaded.filter { it !in publishedNow }
                if (rest.isNotEmpty()) {
                    sink.publish(Jobs.transcribeDiarize(config, label, rest, Jobs.CHAIN_AGENT_SESSION_COMPLETED, notes.all()))
                    _snapshot.update { s -> s.copy(chunks = s.chunks.map { c -> if (c.status == ChunkStatus.UPLOADED) c.copy(status = ChunkStatus.QUEUED) else c }) }
                } else if (uploaded.isEmpty()) {
                    fail("No chunk was uploaded: nothing to transcribe")
                    return
                }
            }
            if (uploaded.isNotEmpty()) {
                if (config.analyze) sink.publish(Jobs.analyze(config, label))
                if (config.syncSiyuan) sink.publish(Jobs.syncSiyuan(label))
                _snapshot.update { it.copy(published = true) }
            }
        } catch (e: Exception) {
            fail("Publishing the take failed: ${e.message}")
        } finally {
            runCatching { sink?.close() }
            runCatching { up?.close() }
        }
    }

    private suspend fun ready(): Pair<ChunkUploader?, JobSink?> = try {
        setup?.await() ?: (null to null)
    } catch (e: Exception) {
        null to null
    }

    private fun chunk(index: Int, f: (ChunkInfo) -> ChunkInfo) =
        _snapshot.update { s -> s.copy(chunks = s.chunks.map { if (it.index == index) f(it) else it }) }

    private fun fail(message: String) = _snapshot.update { it.copy(lastError = message) }
}
