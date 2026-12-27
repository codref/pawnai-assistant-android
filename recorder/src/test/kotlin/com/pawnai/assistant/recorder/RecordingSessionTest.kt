package com.pawnai.assistant.recorder

import java.io.File
import java.io.IOException
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeUploader : ChunkUploader {
        override val bucket = "rec"
        val keys = mutableListOf<String>()
        var failures = 0
        override suspend fun upload(file: File, key: String) {
            check(file.exists())
            if (failures-- > 0) error("boom")
            keys += key
        }
    }

    private class FakeSink : JobSink {
        val jobs = mutableListOf<Map<String, Any?>>()
        var closed = false
        override suspend fun publish(payload: Map<String, Any?>) { jobs += payload }
        override fun close() { closed = true }
    }

    /** 10 Hz, 2 s chunks = 20 samples: tiny numbers, same logic. */
    private val base = RecorderConfig(rate = 10, chunkSeconds = 2, format = "wav", endpoint = "minio:9000", bucket = "rec", accessKey = "a", secretKey = "s")
    private val up = FakeUploader()
    private val sink = FakeSink()
    private val t0 = 1_796_000_000_000L

    private fun RecordingSession.feedSamples(n: Int) = repeat(n / 5) { feed(ShortArray(5) { 100 }) }

    @Test fun endOfSessionPublishesOnceWithEveryChunkAndNote() = runBlocking<Unit> {
        val s = RecordingSession(base, "standup", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        s.start()
        s.feedSamples(25)
        val note = s.note("chiamare Marco")
        s.feedSamples(25)
        val snap = s.stop()

        assertThat(snap.chunks.map { it.durationSec }).containsExactly(2.0, 2.0, 1.0)
        assertThat(snap.chunks.map { it.status }).containsOnly(ChunkStatus.QUEUED)
        assertThat(up.keys.first()).matches("conversations/\\d{12}/\\d{12}_01\\.wav")
        assertThat(sink.jobs.map { it["command"] }).containsExactly("transcribe-diarize")
        val job = sink.jobs[0]
        assertThat(job["session"]).isEqualTo("standup")
        assertThat(job["audio_paths"] as List<*>).hasSize(3).allMatch { (it as String).startsWith("s3://rec/conversations/") }
        assertThat(job["chain_agent"]).isEqualTo(mapOf("command" to "session_completed"))
        assertThat(job["kind"]).isEqualTo("manual")
        // Diarizer settings left to the server unless set.
        assertThat(job).doesNotContainKeys("threshold", "cross_file_threshold", "device")
        val ann = (job["annotations"] as List<*>).single() as Map<*, *>
        assertThat(ann["text"]).isEqualTo("chiamare Marco")
        assertThat(ann["offset_sec"]).isEqualTo(2.5)
        assertThat(note.offsetSec).isEqualTo(2.5)
        assertThat(snap.published).isTrue()
        assertThat(sink.closed).isTrue()
    }

    @Test fun perChunkPublishesEachChunkThenFinalizesTheLast() = runBlocking<Unit> {
        val s = RecordingSession(base.copy(publishMode = RecorderConfig.PER_CHUNK), "x", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        s.start()
        s.feedSamples(20)
        s.note("uno")
        s.feedSamples(15)
        s.stop()
        assertThat(sink.jobs).hasSize(3)
        assertThat(sink.jobs.map { it["chain_agent"] }).containsExactly(false, false, mapOf("command" to "session_completed"))
        // Each note rides on exactly one job: the next one published after it was taken.
        assertThat(sink.jobs.sumOf { (it["annotations"] as? List<*>)?.size ?: 0 }).isEqualTo(1)
        assertThat(sink.jobs[2]["audio_paths"]).isEqualTo(sink.jobs[1]["audio_paths"])
    }

    @Test fun aLiveTakeSendsEveryChunkAsItIsCut() = runBlocking<Unit> {
        // Settings say "one at the end", 2 s chunks; the take is live with 10 s chunks (10 Hz → 100 samples).
        val cfg = base.forTake(live = true, chunkSeconds = 10)
        assertThat(cfg.publishMode).isEqualTo(RecorderConfig.PER_CHUNK)
        assertThat(cfg.chunkSeconds).isEqualTo(10)
        val s = RecordingSession(cfg, "standup", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        assertThat(s.snapshot.value.live).isTrue()
        assertThat(s.snapshot.value.chunkSeconds).isEqualTo(10)
        s.start()
        s.feedSamples(250)
        s.stop()
        // Two full chunks went out while recording, then the tail, then the closing job on the last chunk.
        assertThat(sink.jobs.map { it["chain_agent"] }).containsExactly(false, false, false, mapOf("command" to "session_completed"))
        assertThat(sink.jobs.map { it["session"] }).containsOnly("standup")
    }

    @Test fun takeOptionsOverTheSettings() {
        assertThat(base.forTake(live = false)).isEqualTo(base)
        assertThat(base.forTake(live = false, chunkSeconds = 5).chunkSeconds).isEqualTo(10)
        assertThat(base.forTake(live = true).chunkSeconds).isEqualTo(30)
        assertThat(base.forTake(live = true, chunkSeconds = 900).chunkSeconds).isEqualTo(300)
        assertThat(RecordingSession(base, "x", tmp.root, CoroutineScope(Dispatchers.Unconfined), WavEncoder).snapshot.value.live).isFalse()
    }

    @Test fun aForcedFlushPublishesItsChunkNow() = runBlocking<Unit> {
        val s = RecordingSession(base, "x", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        s.start()
        s.feedSamples(5)
        s.flush()
        s.feedSamples(5)
        s.feedSamples(5)
        s.stop()
        assertThat(sink.jobs).hasSize(2)
        assertThat(sink.jobs[0]["chain_agent"]).isEqualTo(false)
        assertThat(sink.jobs[0]["audio_paths"] as List<*>).hasSize(1)
        // The end-of-session job carries only what was not published yet.
        assertThat(sink.jobs[1]["audio_paths"] as List<*>).hasSize(1).doesNotContainAnyElementsOf(sink.jobs[0]["audio_paths"] as List<*>)
    }

    @Test fun uploadsAreRetriedAndFailuresReported() = runBlocking<Unit> {
        up.failures = 2
        val s = RecordingSession(base, "x", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        s.start(); s.feedSamples(10)
        assertThat(s.stop().chunks.single().status).isEqualTo(ChunkStatus.QUEUED)

        up.failures = 5
        val s2 = RecordingSession(base, "y", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        s2.start(); s2.feedSamples(10)
        val snap = s2.stop()
        assertThat(snap.chunks.single().status).isEqualTo(ChunkStatus.FAILED)
        assertThat(snap.lastError).isNotNull()
        assertThat(snap.published).isFalse()
    }

    @Test fun withoutS3TheChunksStayOnThePhone() = runBlocking<Unit> {
        val s = RecordingSession(base.copy(bucket = ""), "x", tmp.root, this, WavEncoder, { null }, { null }, { t0 })
        s.start(); s.feedSamples(30)
        val snap = s.stop()
        assertThat(snap.chunks.map { it.status }).containsOnly(ChunkStatus.LOCAL)
        assertThat(tmp.root.listFiles()!!.filter { it.extension == "wav" }).hasSize(2)
        assertThat(sink.jobs).isEmpty()
    }

    /** A queue that cannot be opened the first [failures] times. */
    private inner class FlakyQueue(var failures: Int) {
        var opened = 0
        val factory: suspend () -> JobSink? = {
            opened++
            if (failures-- > 0) throw IOException("queue down") else sink
        }
    }

    @Test fun theQueueIsOpenedAgainWhenItFailedAtStart() = runBlocking<Unit> {
        val q = FlakyQueue(failures = 1)
        val s = RecordingSession(base.copy(publishMode = RecorderConfig.PER_CHUNK), "x", tmp.root, this, WavEncoder, { up }, q.factory, { t0 }, queueRetryDelayMs = 1)
        s.start(); s.feedSamples(30)
        val snap = s.stop()
        assertThat(q.opened).isEqualTo(2)
        assertThat(snap.chunks.map { it.status }).containsOnly(ChunkStatus.QUEUED)
        assertThat(sink.jobs.map { it["chain_agent"] }).containsExactly(false, false, mapOf("command" to "session_completed"))
        assertThat(snap.published).isTrue()
    }

    @Test fun aQueueThatNeverOpensKeepsTheChunksUploadedAndSaysWhy() = runBlocking<Unit> {
        val q = FlakyQueue(failures = 100)
        val s = RecordingSession(base, "x", tmp.root, this, WavEncoder, { up }, q.factory, { t0 }, queueRetryDelayMs = 1)
        s.start(); s.feedSamples(30)
        val snap = s.stop()
        assertThat(up.keys).hasSize(2)
        assertThat(snap.chunks.map { it.status }).containsOnly(ChunkStatus.UPLOADED)
        assertThat(snap.lastError).contains("IOException").contains("queue down")
        assertThat(snap.published).isFalse()
        assertThat(sink.jobs).isEmpty()
    }

    @Test fun perChunkSendsTheChunksThatMissedTheirJobAtTheEnd() = runBlocking<Unit> {
        // Down at start and for the first chunk's retries (1 + 3 attempts), up from then on.
        val q = FlakyQueue(failures = 4)
        val s = RecordingSession(base.copy(publishMode = RecorderConfig.PER_CHUNK), "x", tmp.root, this, WavEncoder, { up }, q.factory, { t0 }, queueRetryDelayMs = 1)
        s.start(); s.feedSamples(50)
        val snap = s.stop()
        assertThat(up.keys).hasSize(3)
        val paths = sink.jobs.map { (it["audio_paths"] as List<*>).single() as String }
        // Chunk 1 missed its job and is sent after chunk 2's; chunk 3 is sent and then closes the take.
        assertThat(paths.map { it.substringAfterLast('_') }).containsExactly("02.wav", "03.wav", "01.wav", "03.wav")
        assertThat(sink.jobs.map { it["chain_agent"] }).containsExactly(false, false, false, mapOf("command" to "session_completed"))
        assertThat(snap.chunks.map { it.status }).containsOnly(ChunkStatus.QUEUED)
        assertThat(snap.published).isTrue()
    }

    @Test fun withTheQueueOffChunksAreOnlyUploaded() = runBlocking<Unit> {
        var opened = false
        val s = RecordingSession(base.copy(queueEnabled = false), "x", tmp.root, this, WavEncoder, { up }, { opened = true; sink }, { t0 })
        s.start(); s.feedSamples(30)
        val snap = s.stop()
        assertThat(opened).isFalse()
        assertThat(up.keys).hasSize(2)
        assertThat(snap.lastError).isNull()
        assertThat(sink.jobs).isEmpty()
    }

    @Test fun onlyTranscribeDiarizeJobsWithTheOverridesThatAreSet() = runBlocking<Unit> {
        val cfg = base.copy(threshold = 0.35, crossFileThreshold = 0.5, device = "cuda")
        val s = RecordingSession(cfg, "x", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
        s.start(); s.feedSamples(10); s.stop()
        val job = sink.jobs.single()
        assertThat(job["command"]).isEqualTo("transcribe-diarize")
        assertThat(job["threshold"]).isEqualTo(0.35)
        assertThat(job["cross_file_threshold"]).isEqualTo(0.5)
        assertThat(job["device"]).isEqualTo("cuda")
        // The analysis is the chained session_completed, not a job of its own (no analyze, no sync-siyuan).
        assertThat(job["chain_agent"]).isEqualTo(mapOf("command" to "session_completed"))
    }

    @Test fun wavHeaderAndNaming() {
        val f = File(tmp.root, "a.wav")
        WavEncoder.encode(f, 16000, ShortArray(160))
        assertThat(f.length()).isEqualTo(44L + 320)
        assertThat(f.readBytes().copyOfRange(0, 4).decodeToString()).isEqualTo("RIFF")
        assertThat(SessionNaming.chunkFileName("260223143022", 1, "flac")).isEqualTo("260223143022_01.flac")
        assertThat(ObjectKeyBuilder.build("/x/a.flac", "s1", "", "/conversations/")).isEqualTo("conversations/s1/a.flac")
        assertThat(SessionNameGenerator.normalize("Riunione Più Lunga!")).isEqualTo("riunione-piu-lunga")
        assertThat(SessionNameGenerator.generate()).matches("[a-z]+-[a-z]+(-\\d+)?")
    }

    @Test fun noteAtIsAnchoredOnTheChunkStart() {
        val n = Note.make("x", chunkStartMs = 1_000_000_000_000L, offsetSec = 125.25, zone = ZoneOffset.UTC)
        assertThat(n.at).isEqualTo("2001-09-09T01:48:45Z")
        assertThat(n.payload()["offset_sec"]).isEqualTo(125.25)
    }
}
