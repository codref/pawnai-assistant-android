package com.pawnai.assistant.recorder

import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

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
        assertThat(sink.jobs.map { it["command"] }).containsExactly("transcribe-diarize", "analyze")
        val job = sink.jobs[0]
        assertThat(job["session"]).isEqualTo("standup")
        assertThat(job["audio_paths"] as List<*>).hasSize(3).allMatch { (it as String).startsWith("s3://rec/conversations/") }
        assertThat(job["chain_agent"]).isEqualTo(mapOf("command" to "session_completed"))
        assertThat(job["threshold"]).isEqualTo(0.2)
        val ann = (job["annotations"] as List<*>).single() as Map<*, *>
        assertThat(ann["text"]).isEqualTo("chiamare Marco")
        assertThat(ann["offset_sec"]).isEqualTo(2.5)
        assertThat(note.offsetSec).isEqualTo(2.5)
        assertThat(snap.published).isTrue()
        assertThat(sink.closed).isTrue()
    }

    @Test fun perChunkPublishesEachChunkThenFinalizesTheLast() = runBlocking<Unit> {
        val s = RecordingSession(base.copy(publishMode = RecorderConfig.PER_CHUNK, analyze = false), "x", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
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

    @Test fun aForcedFlushPublishesItsChunkNow() = runBlocking<Unit> {
        val s = RecordingSession(base.copy(analyze = false), "x", tmp.root, this, WavEncoder, { up }, { sink }, { t0 })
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
