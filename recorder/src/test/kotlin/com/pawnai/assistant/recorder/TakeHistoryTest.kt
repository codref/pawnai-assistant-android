package com.pawnai.assistant.recorder

import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TakeHistoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "history.json")

    @Test fun keepsTakesNewestFirstAcrossRestarts() {
        val h = TakeHistory(file())
        h.upsert(TakeRecord("a", "standup", startedAt = 1_000, durationSec = 60.0, chunks = 1))
        h.upsert(TakeRecord("b", "retro", startedAt = 2_000))
        h.upsert(TakeRecord("a", "standup", startedAt = 1_000, durationSec = 90.0, chunks = 2, published = true))
        val again = TakeHistory(file())
        assertThat(again.takes.value.map { it.sessionId }).containsExactly("b", "a")
        assertThat(again.takes.value.last().chunks).isEqualTo(2)
        assertThat(again.takes.value.last().published).isTrue()
    }

    @Test fun aTakeStillRecordingAtLoadWasInterrupted() {
        TakeHistory(file()).upsert(TakeRecord("a", "x", startedAt = 1, recording = true))
        val r = TakeHistory(file()).takes.value.single()
        assertThat(r.recording).isFalse()
        assertThat(r.interrupted).isTrue()
    }

    @Test fun removeCanDeleteTheAudio() {
        val dir = tmp.newFolder("rec")
        File(dir, "a_01.flac").writeText("x")
        File(dir, "a_02.flac").writeText("x")
        File(dir, "b_01.flac").writeText("x")
        val h = TakeHistory(file())
        h.upsert(TakeRecord("a", "x", startedAt = 1, dir = dir.path))
        assertThat(h.audioFiles(h.takes.value.single())).hasSize(2)
        h.remove("a", deleteAudio = true)
        assertThat(h.takes.value).isEmpty()
        assertThat(dir.list()!!.toList()).containsExactly("b_01.flac")
    }

    @Test fun anUnreadableFileStartsEmpty() {
        file().writeText("{not json")
        assertThat(TakeHistory(file()).takes.value).isEmpty()
    }
}
