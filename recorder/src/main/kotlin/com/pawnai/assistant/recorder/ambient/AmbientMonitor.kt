package com.pawnai.assistant.recorder.ambient

import com.pawnai.assistant.recorder.ChunkEncoder
import com.pawnai.assistant.recorder.ChunkUploader
import com.pawnai.assistant.recorder.JobSink
import com.pawnai.assistant.recorder.Jobs
import com.pawnai.assistant.recorder.ObjectKeyBuilder
import com.pawnai.assistant.recorder.PawnQueueSink
import com.pawnai.assistant.recorder.RecorderConfig
import com.pawnai.assistant.recorder.RecorderLog
import com.pawnai.assistant.recorder.S3ChunkUploader
import com.pawnai.assistant.recorder.ambient.AmbientState.CHECKING
import com.pawnai.assistant.recorder.ambient.AmbientState.DISCARDED
import com.pawnai.assistant.recorder.ambient.AmbientState.FAILED
import com.pawnai.assistant.recorder.ambient.AmbientState.LISTENING
import com.pawnai.assistant.recorder.ambient.AmbientState.PROMOTED
import com.pawnai.assistant.recorder.ambient.AmbientState.PUBLISHED
import com.pawnai.assistant.recorder.ambient.AmbientState.REJECTED
import com.pawnai.assistant.recorder.ambient.AmbientState.UNDECIDED
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

data class AmbientSnapshot(
    /** Why frames are dropped right now: [AmbientMonitor.MANUAL] or [AmbientMonitor.ASSISTANT]. */
    val paused: String? = null,
    val current: Candidate? = null,
    /** Newest first. */
    val candidates: List<Candidate> = emptyList(),
    val checker: Boolean = false,
)

/**
 * Turns an always-on microphone into ambient sessions: a port of pawnai-recorder's `AmbientMonitor`,
 * minus the capture (the app feeds 40 ms frames and the VAD decision).
 *
 * Coherent candidates are promoted under a proposed name (`amb-<yymmdd-HHMM>-<slug>`); nothing leaves
 * the phone until the candidate closes, so rename and discard are free until then. On close the chunks
 * are uploaded and one `transcribe-diarize` is published with `kind: ambient` and the closing
 * `chain_agent: {command: session_completed}`. Rejected and undecided candidates stay in [outputDir]
 * (a JSON sidecar next to their chunks) and can be promoted by hand; [purge] drops them after
 * [AmbientSettings.retentionDays].
 *
 * Pausing: while a manual take runs the open candidate is closed; during an assistant turn frames are
 * only dropped, so asking PAWN something mid-meeting does not split the conversation.
 */
class AmbientMonitor(
    private val settings: AmbientSettings,
    private val config: () -> RecorderConfig,
    val outputDir: File,
    private val scope: CoroutineScope,
    private val encoder: ChunkEncoder,
    @Volatile var checker: AmbientCheck? = null,
    private val uploaderFactory: (RecorderConfig) -> ChunkUploader? = { if (it.hasS3()) S3ChunkUploader(it) else null },
    private val sinkFactory: suspend (RecorderConfig) -> JobSink? = { if (it.hasS3()) PawnQueueSink.open(it) else null },
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val rate = AMBIENT_RATE
    private val lock = Any()
    private val seg = Segmenter(settings, rate)
    private val candidates = linkedMapOf<String, Candidate>()
    private var current: Candidate? = null
    private var buf = mutableListOf<ShortArray>()
    private var bufS = 0.0
    private var checkAudio = mutableListOf<ShortArray>()
    private var checkAudioS = 0.0
    private var chunkIndex = 0
    /** Candidate duration at the last progress notify / sidecar save (live speech and duration). */
    private var notifiedS = 0.0
    private var savedS = 0.0
    private var pausedReason: String? = null
    private var lastPurge = Long.MIN_VALUE

    private val _snapshot = MutableStateFlow(AmbientSnapshot())
    val snapshot: StateFlow<AmbientSnapshot> = _snapshot.asStateFlow()

    /** Disk work, in order (chunk writes before the finalize that uploads them). */
    private val serial = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val jobs = Collections.synchronizedSet(mutableSetOf<Job>())

    init {
        load()
        scope.launch(Dispatchers.IO) { for (task in serial) runCatching { task() } }
        notifyChanged()
    }

    private val chunkS get() = if (settings.chunkS > 0) settings.chunkS else config().chunkSeconds.toDouble().coerceAtLeast(10.0)
    private val extension get() = if (config().format.lowercase() == "wav") "wav" else "flac"

    // -- audio --------------------------------------------------------------------------------

    /**
     * One 40 ms frame at 16 kHz. [pause]: [MANUAL] or [ASSISTANT] to drop it; else [speech] is asked
     * (the VAD runs only when the frame is used).
     */
    fun frame(frame: ShortArray, pause: String?, speech: () -> Boolean) {
        synchronized(lock) {
            if (pause != pausedReason) {
                pausedReason = pause
                if (pause == MANUAL) { handle(seg.close(pause)); seg.reset() }
                notifyChanged()
            }
        }
        maybePurge()
        if (pause != null) return
        val sp = speech()
        synchronized(lock) { handle(seg.feed(frame, sp)); progress() }
    }

    /** Close the open candidate (ambient switched off, the service stopping). */
    fun stop() {
        synchronized(lock) { handle(seg.close("disabled")); seg.reset() }
        notifyChanged()
    }

    // -- user actions -------------------------------------------------------------------------

    fun get(cid: String): Candidate? = synchronized(lock) { candidates[cid]?.copy() }

    fun rename(cid: String, label: String): Candidate = synchronized(lock) {
        val c = need(cid)
        check(c.state != PUBLISHED) { "already published" }
        val new = AmbientNames.clean(label)
        require(new.isNotEmpty()) { "label is empty" }
        c.label = new
        save(c)
        c.copy()
    }.also { notifyChanged() }

    /** Drop a candidate (open or closed) and delete its local audio. */
    fun discard(cid: String): Candidate = synchronized(lock) {
        val c = need(cid)
        check(c.state != PUBLISHED) { "already published" }
        c.state = DISCARDED
        c.chunks.forEach { File(it).delete() }
        c.chunks = emptyList()
        if (c === current) {
            checkAudio = mutableListOf(); checkAudioS = 0.0
            buf = mutableListOf(); bufS = 0.0
        }
        save(c)
        c.copy()
    }.also { notifyChanged() }

    /** Keep a candidate as a session. A closed one is uploaded now. */
    fun promote(cid: String, label: String? = null): Candidate {
        val c = synchronized(lock) {
            val c = need(cid)
            check(c.state != PUBLISHED) { "already published" }
            check(!(c.state == DISCARDED && c.chunks.isEmpty())) { "discarded: audio is gone" }
            if (!label.isNullOrBlank()) c.label = AmbientNames.clean(label)
            if (c.label.isNullOrEmpty()) c.label = AmbientNames.proposed(settings.namePrefix, c.startedAt, "")
            c.state = PROMOTED
            c.error = null
            save(c)
            c
        }
        if (c.closed) finalizeAsync(c)
        notifyChanged()
        return c.copy()
    }

    /**
     * Close the open conversation now, keep it and upload it. Listening resumes from scratch.
     * Null when nothing is open.
     */
    fun cut(label: String? = null, reason: String = "cut"): Candidate? {
        val c = synchronized(lock) {
            val c = current ?: return null
            if (c.state != DISCARDED) {
                if (!label.isNullOrBlank()) c.label = AmbientNames.clean(label)
                if (c.label.isNullOrEmpty()) c.label = AmbientNames.proposed(settings.namePrefix, c.startedAt, c.title)
                c.state = PROMOTED
                c.error = null
            }
            val events = seg.close(reason)
            if (events.isNotEmpty()) handle(events) else close(reason)
            seg.reset()
            c.copy()
        }
        notifyChanged()
        return c
    }

    /** The open candidate, if any. */
    fun current(): Candidate? = synchronized(lock) { current?.copy() }

    /** Delete kept (rejected / undecided / discarded / failed) candidates past retention. */
    fun purge(nowMs: Long = now()): List<String> {
        val cutoff = Instant.ofEpochMilli(nowMs).minusMillis((settings.retentionDays * 86_400_000).toLong())
        val removed = mutableListOf<String>()
        synchronized(lock) {
            for ((cid, c) in candidates.entries.toList()) {
                if (c.state !in AmbientState.KEEP || !c.closed || c === current) continue
                val closed = runCatching { OffsetDateTime.parse(c.closedAt).toInstant() }.getOrNull() ?: continue
                if (closed.isAfter(cutoff)) continue
                c.chunks.forEach { File(it).delete() }
                sidecar(cid).delete()
                candidates.remove(cid)
                removed += cid
            }
        }
        if (removed.isNotEmpty()) notifyChanged()
        return removed
    }

    /** Waits until every queued write, check and upload has finished (tests, shutdown). */
    suspend fun idle() {
        while (true) {
            val marker = CompletableDeferred<Unit>()
            serial.send { marker.complete(Unit) }
            marker.await()
            val running = synchronized(jobs) { jobs.toList() }
            if (running.isEmpty()) return
            running.joinAll()
        }
    }

    // -- segment events -----------------------------------------------------------------------

    private fun handle(events: List<SegEvent>) {
        for (ev in events) when (ev) {
            SegEvent.Open -> open()
            is SegEvent.Audio -> audio(ev.pcm)
            SegEvent.Check -> checkAsync(current, final = false)
            is SegEvent.Close -> close(ev.reason)
        }
    }

    private fun open() {
        val t = OffsetDateTime.ofInstant(Instant.ofEpochMilli(now()), zone)
        val cid = t.format(ID_STAMP) + "-" + UUID.randomUUID().toString().replace("-", "").take(4)
        val c = Candidate(id = cid, startedAt = iso(t))
        current = c
        candidates[cid] = c
        buf = mutableListOf(); bufS = 0.0
        checkAudio = mutableListOf(); checkAudioS = 0.0
        chunkIndex = 0
        notifiedS = 0.0; savedS = 0.0
        save(c)
        notifyChanged()
    }

    private fun audio(pcm: ShortArray) {
        val c = current ?: return
        if (c.state == DISCARDED) return
        val secs = pcm.size.toDouble() / rate
        c.durationS = round1(seg.durationS)
        c.speechS = round1(seg.speechS)
        if (checkAudioS < settings.checkMaxAudioS) { checkAudio += pcm; checkAudioS += secs }
        buf += pcm
        bufS += secs
        if (bufS >= chunkS) flushChunk(c)
    }

    /**
     * The open row's speech and duration, about once a second (the sidecar every 10 s). Per frame,
     * not per [SegEvent.Audio]: the segmenter holds silence back, so audio events stop during pauses.
     */
    private fun progress() {
        val c = current ?: return
        if (!seg.open) return
        c.durationS = round1(seg.durationS)
        c.speechS = round1(seg.speechS)
        if (c.durationS - savedS >= SAVE_EVERY_S) { savedS = c.durationS; save(c) }
        if (c.durationS - notifiedS >= NOTIFY_EVERY_S) { notifiedS = c.durationS; notifyChanged() }
    }

    private fun flushChunk(c: Candidate) {
        if (buf.isEmpty()) return
        val pcm = Segmenter.concat(buf)
        buf = mutableListOf(); bufS = 0.0
        chunkIndex += 1
        val file = File(outputDir, "${c.id}_${"%02d".format(chunkIndex)}.$extension")
        serial.trySend {
            try {
                encoder.encode(file, rate, pcm)
                synchronized(lock) {
                    if (c.state == DISCARDED) file.delete() else { c.chunks = c.chunks + file.path; save(c) }
                }
            } catch (e: Exception) {
                synchronized(lock) { c.error = e.message ?: e.toString(); save(c) }
            }
            notifyChanged()
        }
    }

    private fun close(reason: String) {
        val c = current ?: return
        current = null
        c.durationS = round1(seg.durationS)
        c.speechS = round1(seg.speechS)
        if (c.state != DISCARDED) flushChunk(c)
        c.closedAt = iso(OffsetDateTime.ofInstant(Instant.ofEpochMilli(now()), zone))
        c.closeReason = reason
        when {
            c.state == PROMOTED -> { save(c); finalizeAsync(c) }
            c.state == LISTENING ->
                if (c.speechS < settings.minCloseSpeechS) {
                    c.state = REJECTED; c.reason = "too short"; save(c)
                } else checkAsync(c, final = true)
            c.state == UNDECIDED && c.checks < 2 -> checkAsync(c, final = true)
            // CHECKING: the running check finalizes it; REJECTED / DISCARDED: kept.
            else -> save(c)
        }
        checkAudio = mutableListOf(); checkAudioS = 0.0
        notifyChanged()
    }

    // -- coherence check ----------------------------------------------------------------------

    private fun checkAsync(c: Candidate?, final: Boolean) {
        if (c == null || c.state == DISCARDED) return
        val checker = checker
        if (checker == null) {
            c.state = UNDECIDED; c.reason = "no checker"; save(c); notifyChanged()
            return
        }
        val pcm = if (checkAudio.isNotEmpty()) Segmenter.concat(checkAudio) else null
        if (pcm == null || pcm.isEmpty()) {
            c.state = REJECTED; c.reason = "no audio"; save(c)
            return
        }
        c.state = CHECKING
        c.checks += 1
        save(c)
        notifyChanged()
        track { runCheck(c, checker, pcm) }
    }

    private suspend fun runCheck(c: Candidate, checker: AmbientCheck, pcm: ShortArray) {
        val v = try {
            checker.check(pcm, rate)
        } catch (e: Exception) {
            Verdict(null, reason = "check failed: ${e.message}")
        }
        val finalize = synchronized(lock) {
            if (c.state != CHECKING) return // promoted / rejected / discarded by hand meanwhile
            c.title = v.title.ifEmpty { c.title }
            c.reason = v.reason
            c.language = v.language
            when (v.coherent) {
                true -> {
                    c.state = PROMOTED
                    if (c.label.isNullOrEmpty()) c.label = AmbientNames.proposed(settings.namePrefix, c.startedAt, v.slug.ifEmpty { c.title })
                }
                false -> c.state = REJECTED
                null -> c.state = UNDECIDED
            }
            save(c)
            c.state == PROMOTED && c.closed
        }
        if (finalize) finalizeAsync(c)
        notifyChanged()
    }

    // -- upload + publish ---------------------------------------------------------------------

    /** After the chunk writes queued so far. */
    private fun finalizeAsync(c: Candidate) {
        serial.trySend { track { finalize(c) } }
    }

    /** Upload a closed, promoted candidate and publish its diarize job. */
    private suspend fun finalize(c: Candidate) {
        val cfg = config()
        val label = synchronized(lock) { c.label ?: c.id }
        val chunks = synchronized(lock) { c.chunks.toList() }
        try {
            check(chunks.isNotEmpty()) { "no audio chunks" }
            val up = uploaderFactory(cfg) ?: error("S3 upload / queue not configured")
            up.use {
                val sink = sinkFactory(cfg) ?: error("S3 upload / queue not configured")
                sink.use {
                    val keys = chunks.map { path ->
                        val f = File(path)
                        ObjectKeyBuilder.build(f.name, label, prefix = cfg.prefix).also { key -> up.upload(f, key) }
                    }
                    sink.publish(
                        Jobs.transcribeDiarize(
                            cfg, label, keys.map { Jobs.uri(up.bucket, it) }, Jobs.CHAIN_AGENT_SESSION_COMPLETED,
                            extra = mapOf("kind" to AMBIENT_KIND),
                        ),
                    )
                    synchronized(lock) { c.s3Keys = keys; c.state = PUBLISHED; c.error = null; save(c) }
                    RecorderLog.i("[ambient ${c.id}] '$label' published: ${keys.size} chunk(s)")
                }
            }
        } catch (e: Exception) {
            RecorderLog.e("[ambient ${c.id}] '$label' upload/publish failed", e)
            synchronized(lock) { c.state = FAILED; c.error = RecorderLog.describe(e); save(c) }
        }
        notifyChanged()
    }

    // -- persistence --------------------------------------------------------------------------

    private fun sidecar(cid: String) = File(outputDir, "$cid.json")

    private fun save(c: Candidate) {
        runCatching {
            outputDir.mkdirs()
            val tmp = File(outputDir, "${c.id}.json.tmp")
            tmp.writeText(Candidate.encode(c))
            if (!tmp.renameTo(sidecar(c.id))) { sidecar(c.id).delete(); tmp.renameTo(sidecar(c.id)) }
        }
    }

    private fun load() {
        val files = outputDir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        for (f in files) {
            val c = runCatching { Candidate.decode(f.readText()) }.getOrNull() ?: continue
            if (!c.closed) { // the app died mid-candidate
                c.closedAt = c.startedAt
                c.closeReason = "interrupted"
                if (c.state == LISTENING || c.state == CHECKING) { c.state = UNDECIDED; c.reason = "interrupted" }
                save(c)
            } else if (c.state == CHECKING) {
                c.state = UNDECIDED
                save(c)
            }
            candidates[c.id] = c
        }
    }

    // -- helpers ------------------------------------------------------------------------------

    private fun maybePurge() {
        val t = now()
        if (lastPurge != Long.MIN_VALUE && t - lastPurge < 3_600_000) return
        lastPurge = t
        serial.trySend { purge(t) }
    }

    private fun track(block: suspend () -> Unit) {
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) { block() }
        jobs += job
        job.invokeOnCompletion { jobs -= job }
        job.start()
    }

    private fun need(cid: String): Candidate = candidates[cid] ?: throw NoSuchElementException(cid)

    private fun notifyChanged() {
        val snap = synchronized(lock) {
            AmbientSnapshot(
                paused = pausedReason,
                current = current?.copy(),
                candidates = candidates.values.sortedByDescending { it.startedAt }.map { it.copy() },
                checker = checker != null,
            )
        }
        _snapshot.value = snap
    }

    companion object {
        const val MANUAL = "manual"
        const val ASSISTANT = "assistant"
        private const val NOTIFY_EVERY_S = 1.0
        private const val SAVE_EVERY_S = 10.0
        private val ID_STAMP = DateTimeFormatter.ofPattern("yyMMddHHmmss")

        private fun iso(t: OffsetDateTime) = t.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        private fun round1(v: Double) = Math.round(v * 10) / 10.0
    }
}
