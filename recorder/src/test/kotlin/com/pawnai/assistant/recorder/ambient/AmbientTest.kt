package com.pawnai.assistant.recorder.ambient

import com.pawnai.assistant.recorder.ChunkUploader
import com.pawnai.assistant.recorder.JobSink
import com.pawnai.assistant.recorder.RecorderConfig
import com.pawnai.assistant.recorder.WavEncoder
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.data.Offset
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SegmenterTest {
    /** Tiny numbers, same logic: 10 frames of speech in 25 open; 5 frames pre-roll; 10 silent frames close. */
    private val s = AmbientSettings(openSpeechS = 0.4, openWindowS = 1.0, preRollS = 0.2, closeGapS = 0.4, tailKeepS = 0.08, checkAfterS = 0.8, maxDurationS = 4.0)
    private fun f(v: Int = 0) = ShortArray(AMBIENT_FRAME) { v.toShort() }

    @Test fun opensOnEnoughSpeechInTheWindowWithThePreRoll() {
        val seg = Segmenter(s)
        repeat(30) { assertThat(seg.feed(f(), false)).isEmpty() }
        repeat(9) { assertThat(seg.feed(f(1), true)).isEmpty() }
        val ev = seg.feed(f(1), true)
        assertThat(ev[0]).isEqualTo(SegEvent.Open)
        assertThat((ev[1] as SegEvent.Audio).pcm.size).isEqualTo(5 * AMBIENT_FRAME)
        assertThat(seg.open).isTrue()
        assertThat(seg.speechS).isEqualTo(0.4, Offset.offset(1e-9))
    }

    @Test fun scatteredSpeechOutsideTheWindowDoesNotOpen() {
        val seg = Segmenter(s)
        // One speech frame in three: 8 or 9 in any 25-frame window, never 10.
        repeat(300) { assertThat(seg.feed(f(), it % 3 == 0)).isEmpty() }
    }

    @Test fun silenceClosesKeepingOnlyTheTail() {
        val seg = Segmenter(s)
        repeat(10) { seg.feed(f(1), true) }
        val out = (1..10).flatMap { seg.feed(f(), false) }
        assertThat(out).hasSize(2)
        assertThat((out[0] as SegEvent.Audio).pcm.size).isEqualTo(2 * AMBIENT_FRAME)
        assertThat(out[1]).isEqualTo(SegEvent.Close("silence"))
        assertThat(seg.open).isFalse()
    }

    @Test fun speechAfterAPauseCarriesTheSilenceAlong() {
        val seg = Segmenter(s)
        repeat(10) { seg.feed(f(1), true) }
        repeat(3) { assertThat(seg.feed(f(), false)).isEmpty() }
        val ev = seg.feed(f(1), true)
        assertThat((ev.single() as SegEvent.Audio).pcm.size).isEqualTo(4 * AMBIENT_FRAME)
    }

    @Test fun asksForTheCheckOnceAndClosesAtMaxDuration() {
        val seg = Segmenter(s)
        repeat(10) { seg.feed(f(1), true) }
        val events = (1..100).flatMap { seg.feed(f(1), true) } // closes at 4 s, too soon to reopen
        assertThat(events.count { it == SegEvent.Check }).isEqualTo(1)
        assertThat(events.filterIsInstance<SegEvent.Close>().map { it.reason }).containsExactly("max_duration")
    }
}

class AmbientMonitorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun tearDown() = scope.cancel()

    private class FakeUploader : ChunkUploader {
        override val bucket = "rec"
        val keys = mutableListOf<String>()
        override suspend fun upload(file: File, key: String) { check(file.exists()); keys += key }
    }

    private class FakeSink : JobSink {
        val jobs = mutableListOf<Map<String, Any?>>()
        override suspend fun publish(payload: Map<String, Any?>) { jobs += payload }
    }

    private val settings = AmbientSettings(
        openSpeechS = 0.4, openWindowS = 1.0, preRollS = 0.2, closeGapS = 0.4, tailKeepS = 0.08,
        checkAfterS = 2.0, minCloseSpeechS = 1.0, chunkS = 1.0,
    )
    private val config = RecorderConfig(format = "wav", endpoint = "minio:9000", bucket = "rec", accessKey = "a", secretKey = "s")
    private val up = FakeUploader()
    private val sink = FakeSink()
    private var clock = 1_796_000_000_000L // 2026-11-30T...Z

    private fun monitor(checker: AmbientCheck? = AmbientCheck { _, _ -> Verdict(true, "Riunione settimanale", "weekly-sync", "it", "a meeting") }) =
        AmbientMonitor(settings, { config }, tmp.root, scope, WavEncoder, checker, { up }, { sink }, { clock }, ZoneOffset.UTC)

    private fun AmbientMonitor.talk(frames: Int, pause: String? = null) = repeat(frames) { frame(ShortArray(AMBIENT_FRAME) { 500 }, pause) { true } }
    private fun AmbientMonitor.hush(frames: Int) = repeat(frames) { frame(ShortArray(AMBIENT_FRAME), null) { false } }

    @Test fun aConversationIsCheckedPromotedAndPublishedOnClose() = runBlocking<Unit> {
        val m = monitor()
        m.talk(80) // 3.2 s of speech: opens, checks at 2 s
        m.idle()
        assertThat(m.current()!!.state).isEqualTo(AmbientState.PROMOTED)
        assertThat(m.current()!!.label).matches("amb-\\d{6}-\\d{4}-weekly-sync")
        assertThat(sink.jobs).isEmpty() // nothing leaves until it closes
        m.hush(10)
        m.idle()
        val c = m.snapshot.value.candidates.single()
        assertThat(c.state).isEqualTo(AmbientState.PUBLISHED)
        assertThat(c.title).isEqualTo("Riunione settimanale")
        assertThat(c.chunks).hasSizeGreaterThanOrEqualTo(3)
        val job = sink.jobs.single()
        assertThat(job["command"]).isEqualTo("transcribe-diarize")
        assertThat(job["kind"]).isEqualTo("ambient")
        assertThat(job["session"]).isEqualTo(c.label)
        assertThat(job["chain_agent"]).isEqualTo(mapOf("command" to "session_completed"))
        assertThat(job["audio_paths"] as List<*>).hasSize(c.chunks.size).allMatch { (it as String).startsWith("s3://rec/conversations/${c.label}/") }
    }

    @Test fun tooLittleSpeechIsRejectedWithoutACheck() = runBlocking<Unit> {
        var asked = 0
        val m = monitor { _, _ -> asked++; Verdict(true) }
        m.talk(12)
        m.hush(10)
        m.idle()
        val c = m.snapshot.value.candidates.single()
        assertThat(c.state).isEqualTo(AmbientState.REJECTED)
        assertThat(c.reason).isEqualTo("too short")
        assertThat(asked).isZero()
        assertThat(sink.jobs).isEmpty()
    }

    @Test fun aRejectedCandidateStaysAndCanBePromotedByHand() = runBlocking<Unit> {
        val m = monitor { _, _ -> Verdict(false, reason = "tv") }
        m.talk(40)
        m.hush(10)
        m.idle()
        val c = m.snapshot.value.candidates.single()
        assertThat(c.state).isEqualTo(AmbientState.REJECTED)
        m.promote(c.id, "cena con Anna")
        m.idle()
        assertThat(m.get(c.id)!!.state).isEqualTo(AmbientState.PUBLISHED)
        assertThat(sink.jobs.single()["session"]).isEqualTo("cena-con-anna")
    }

    @Test fun withoutACheckerTheCandidateIsUndecided() = runBlocking<Unit> {
        val m = monitor(checker = null)
        m.talk(40); m.hush(10); m.idle()
        assertThat(m.snapshot.value.candidates.single().state).isEqualTo(AmbientState.UNDECIDED)
    }

    @Test fun discardDropsTheAudioAndNothingIsPublished() = runBlocking<Unit> {
        val m = monitor()
        m.talk(40)
        m.idle()
        val id = m.current()!!.id
        m.discard(id)
        m.talk(20); m.hush(10); m.idle()
        val c = m.get(id)!!
        assertThat(c.state).isEqualTo(AmbientState.DISCARDED)
        assertThat(c.chunks).isEmpty()
        assertThat(tmp.root.listFiles()!!.filter { it.extension == "wav" }).isEmpty()
        assertThat(sink.jobs).isEmpty()
    }

    @Test fun cutClosesAndUploadsNow() = runBlocking<Unit> {
        val m = monitor(checker = null)
        m.talk(20)
        val c = m.cut()!!
        m.idle()
        assertThat(m.get(c.id)!!.state).isEqualTo(AmbientState.PUBLISHED)
        assertThat(m.current()).isNull()
        assertThat(m.cut()).isNull()
    }

    @Test fun theOpenCandidateShowsLiveSpeechAndDuration() = runBlocking<Unit> {
        val m = monitor(checker = null)
        m.talk(10) // opens: pre-roll + 0.4 s of speech
        m.talk(30) // +1.2 s
        val live = m.snapshot.value.current!!
        assertThat(live.speechS).isGreaterThanOrEqualTo(1.0) // refreshed about once a second
        assertThat(live.durationS).isGreaterThanOrEqualTo(1.0)
    }

    @Test fun cutOnADiscardedCandidateOnlyClosesIt() = runBlocking<Unit> {
        val m = monitor(checker = null)
        m.talk(20)
        val id = m.current()!!.id
        m.discard(id)
        val c = m.cut()!!
        m.idle()
        assertThat(c.state).isEqualTo(AmbientState.DISCARDED)
        assertThat(c.label).isNull()
        assertThat(m.current()).isNull()
        assertThat(sink.jobs).isEmpty()
    }

    @Test fun aManualTakeClosesTheCandidateAnAssistantTurnDoesNot() = runBlocking<Unit> {
        val m = monitor(checker = null)
        m.talk(20)
        m.talk(200, pause = AmbientMonitor.ASSISTANT) // frames dropped, nothing closes
        assertThat(m.current()).isNotNull()
        assertThat(m.snapshot.value.paused).isEqualTo(AmbientMonitor.ASSISTANT)
        m.talk(5)
        m.talk(1, pause = AmbientMonitor.MANUAL)
        assertThat(m.current()).isNull()
        m.idle()
        assertThat(m.snapshot.value.candidates.single().closeReason).isEqualTo("manual")
    }

    @Test fun anInterruptedCandidateIsReloadedAsUndecidedAndOldOnesArePurged() = runBlocking<Unit> {
        File(tmp.root, "a.json").writeText(Candidate.encode(Candidate("a", "2026-11-20T10:00:00Z", state = AmbientState.LISTENING)))
        File(tmp.root, "b.json").writeText(Candidate.encode(Candidate("b", "2026-11-30T10:00:00Z", state = AmbientState.PUBLISHED, closedAt = "2026-11-30T11:00:00Z")))
        File(tmp.root, "a_01.wav").writeText("x")
        val m = monitor()
        val a = m.get("a")!!
        assertThat(a.state).isEqualTo(AmbientState.UNDECIDED)
        assertThat(a.closeReason).isEqualTo("interrupted")
        assertThat(m.purge()).containsExactly("a") // past 3 days; published ones are never purged
        assertThat(File(tmp.root, "a.json")).doesNotExist()
        assertThat(m.get("b")).isNotNull()
    }

    @Test fun aPublishedCandidateCannotBeDiscarded() = runBlocking<Unit> {
        val m = monitor(checker = null)
        m.talk(20)
        val c = m.cut()!!
        m.idle()
        assertThatThrownBy { m.discard(c.id) }.hasMessage("already published")
    }

    @Test fun withoutS3ThePromotedCandidateFails() = runBlocking<Unit> {
        val m = AmbientMonitor(settings, { RecorderConfig(format = "wav") }, tmp.root, scope, WavEncoder, null, now = { clock })
        m.talk(20)
        val c = m.cut()!!
        m.idle()
        assertThat(m.get(c.id)!!.state).isEqualTo(AmbientState.FAILED)
        assertThat(m.get(c.id)!!.error).contains("not configured")
    }
}

class AmbientCheckerTest {
    @Test fun parsesAVerdictOutOfChatter() {
        val v = AmbientChecker.parseVerdict("Sure! ```json\n{\"coherent\": true, \"title\": \"Piano ferie\", \"slug\": \"piano-ferie\", \"reason\": \"two people plan\"}\n```")!!
        assertThat(v.coherent).isTrue()
        assertThat(v.slug).isEqualTo("piano-ferie")
        assertThat(AmbientChecker.parseVerdict("{\"coherent\": \"yes\"}")).isNull()
        assertThat(AmbientChecker.parseVerdict("no json")).isNull()
    }

    @Test fun fewWordsAreNotAConversationAndJudgesFallThrough() = runBlocking<Unit> {
        val pcm = ShortArray(16_000 * 70)
        val few = AmbientChecker({ "ciao" }, listOf { "{\"coherent\": true}" })
        assertThat(few.check(pcm, 16_000)).isEqualTo(Verdict(false, reason = "only 3 words"))

        val pieces = mutableListOf<Int>()
        val words = (1..10).joinToString(" ") { "parola$it" }
        val c = AmbientChecker({ pieces += it.size; words }, listOf({ error("down") }, { "nothing" }, { "{\"coherent\": false, \"reason\": \"tv\"}" }))
        assertThat(c.check(pcm, 16_000)).isEqualTo(Verdict(false, reason = "tv"))
        assertThat(pieces).containsExactly(480_000, 480_000, 160_000)

        val down = AmbientChecker({ null }, listOf { "{\"coherent\": true}" })
        assertThat(down.check(pcm, 16_000).coherent).isNull()
    }

    @Test fun namesArePathSafe() {
        assertThat(AmbientNames.slugify("Riunione: però è già fatto!")).isEqualTo("riunione-pero-e-gia-fatto")
        assertThat(AmbientNames.clean("amb-261130-1000-x")).isEqualTo("amb-261130-1000-x")
        assertThat(AmbientNames.proposed("amb", "2026-11-30T10:05:00Z", "Weekly Sync")).isEqualTo("amb-261130-1005-weekly-sync")
    }
}
