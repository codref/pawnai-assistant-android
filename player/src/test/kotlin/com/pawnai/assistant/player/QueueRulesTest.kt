package com.pawnai.assistant.player

import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.sdk.Track
import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

internal fun e(key: String, kind: String = "audio", audio: Boolean = true, podcast: Boolean = false, resume: Double = 0.0, seconds: Double? = 200.0, album: String = "") =
    QueueEntry(key, "item-$key", "Title $key", kind = kind, audio = audio, podcast = podcast, resumeS = resume, seconds = seconds, album = album)

internal fun queue(vararg keys: String, at: String = keys.first(), playing: Boolean = true) =
    QueueState(entries = keys.map { e(it) }, currentKey = at, playing = playing)

class QueueRulesTest {
    private val list = listOf(e("a"), e("b", kind = "article", audio = false), e("c"))
    private fun QueueState.keys() = entries.joinToString("") { it.key }

    @Test fun `next skips an article with no narration and stops at the end`() {
        assertThat(QueueRules.nextKey(list, "a", RepeatMode.OFF, auto = true)).isEqualTo("c")
        assertThat(QueueRules.nextKey(list, "c", RepeatMode.OFF, auto = true)).isEmpty()
        assertThat(QueueRules.nextKey(list, "c", RepeatMode.ALL, auto = true)).isEqualTo("a")
        assertThat(QueueRules.nextKey(list, "gone", RepeatMode.ALL, auto = true)).isEmpty()
    }

    @Test fun `repeat one holds only when the track ends by itself`() {
        assertThat(QueueRules.nextKey(list, "a", RepeatMode.ONE, auto = true)).isEqualTo("a")
        assertThat(QueueRules.nextKey(list, "a", RepeatMode.ONE, auto = false)).isEqualTo("c")
    }

    @Test fun `previous mirrors next`() {
        assertThat(QueueRules.prevKey(list, "c", RepeatMode.OFF)).isEqualTo("a")
        assertThat(QueueRules.prevKey(list, "a", RepeatMode.OFF)).isEmpty()
        assertThat(QueueRules.prevKey(list, "a", RepeatMode.ALL)).isEqualTo("c")
    }

    @Test fun `music starts from the top, spoken audio resumes, a finished one restarts`() {
        assertThat(QueueRules.startAt(e("a", resume = 90.0))).isEqualTo(0.0)
        assertThat(QueueRules.startAt(e("a", podcast = true, resume = 90.0))).isEqualTo(90.0)
        assertThat(QueueRules.startAt(e("a", kind = "article", resume = 197.0))).isEqualTo(0.0)
        assertThat(QueueRules.startAt(e("a", podcast = true, resume = 90.0), queuePosition = 40.0)).isEqualTo(40.0)
    }

    @Test fun `insert goes after the current track or last`() {
        val q = queue("a", "b", "c", at = "b")
        assertThat(QueueRules.edit(q, QueueEdit.Insert(listOf(e("x"), e("y")), next = true)).keys()).isEqualTo("abxyc")
        assertThat(QueueRules.edit(q, QueueEdit.Insert(listOf(e("x")), next = false)).keys()).isEqualTo("abcx")
        val first = QueueRules.edit(QueueState(), QueueEdit.Insert(listOf(e("x")), next = true))
        assertThat(first.currentKey).isEqualTo("x")
        assertThat(first.playing).isFalse()
    }

    @Test fun `removing the current track moves on to the one after it`() {
        val q = queue("a", "b", "c", at = "b").copy(positionS = 30.0)
        val after = QueueRules.edit(q, QueueEdit.Remove(setOf("b")))
        assertThat(after.currentKey).isEqualTo("c")
        assertThat(after.positionS).isEqualTo(0.0)
        assertThat(QueueRules.edit(q, QueueEdit.Remove(setOf("b", "c"))).currentKey).isEqualTo("a")
        val none = QueueRules.edit(q, QueueEdit.Remove(setOf("a", "b", "c")))
        assertThat(none.empty).isTrue()
        assertThat(none.playing).isFalse()
    }

    @Test fun `move puts a track before another or last`() {
        val q = queue("a", "b", "c", "d")
        assertThat(QueueRules.edit(q, QueueEdit.Move("d", "b")).keys()).isEqualTo("adbc")
        assertThat(QueueRules.edit(q, QueueEdit.Move("a", "")).keys()).isEqualTo("bcda")
        assertThat(QueueRules.edit(q, QueueEdit.Move("gone", "a"))).isEqualTo(q)
    }

    @Test fun `shuffle keeps what was heard and turns back`() {
        val q = queue("a", "b", "c", "d", "e", "f", at = "b")
        val on = QueueRules.edit(q, QueueEdit.Shuffle(true), Random(4))
        assertThat(on.keys()).startsWith("ab").isNotEqualTo("abcdef")
        assertThat(on.entries).hasSameElementsAs(q.entries)
        val added = QueueRules.edit(on, QueueEdit.Insert(listOf(e("x")), next = true))
        val off = QueueRules.edit(added, QueueEdit.Shuffle(false))
        assertThat(off.keys()).isEqualTo("abcdefx")
        assertThat(off.currentKey).isEqualTo("b")
        assertThat(off.shuffle).isFalse()
    }

    @Test fun `a new queue with shuffle on starts at the chosen track and loses none`() {
        val r = QueueRules.edit(queue("z").copy(shuffle = true), QueueEdit.Replace(listOf(e("a"), e("b"), e("c"), e("d")), index = 2), Random(1))
        assertThat(r.keys()).startsWith("c").hasSize(4)
        assertThat(r.currentKey).isEqualTo("c")
        assertThat(QueueRules.edit(r, QueueEdit.Shuffle(false)).keys()).isEqualTo("abcd")
    }

    @Test fun `clear played keeps the current track first`() {
        assertThat(QueueRules.edit(queue("a", "b", "c", at = "b"), QueueEdit.ClearPlayed).keys()).isEqualTo("bc")
        assertThat(QueueRules.edit(queue("a", "b"), QueueEdit.Clear).empty).isTrue()
    }

    @Test fun `replace starts where asked`() {
        val r = QueueRules.edit(queue("z"), QueueEdit.Replace(listOf(e("a"), e("b")), index = 1, positionS = 12.0))
        assertThat(r.currentKey).isEqualTo("b")
        assertThat(r.positionS).isEqualTo(12.0)
        assertThat(r.playing).isTrue()
    }

    @Test fun `time left counts from the second we are at`() {
        assertThat(QueueRules.remainingS(queue("a", "b", "c", at = "b"), 50.0)).isEqualTo(350.0)
    }

    @Test fun `a track becomes an entry and back`() {
        val t = Track("i1", "Ep 4", "https://x", kind = "audio", artist = "Host", podcast = "Show", startS = 60.0, seconds = 900.0)
        val entry = QueueEntry.of(t, "k")
        assertThat(entry.podcast).isTrue()
        assertThat(entry.track("https://x").startS).isEqualTo(60.0)
    }
}
