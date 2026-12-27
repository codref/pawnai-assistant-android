package com.pawnai.assistant.player

import com.pawnai.assistant.sdk.Chapter
import kotlin.math.PI
import kotlin.math.sin
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

class SoundRulesTest {
    @Test fun `songs crossfade, spoken words and albums do not`() {
        fun at(a: QueueEntry, b: QueueEntry?, s: Int = 6, shuffle: Boolean = false) = Crossfade.startS(a, b, s, 200.0, shuffle)
        assertThat(at(e("a"), e("b"))).isEqualTo(194.0)
        assertThat(at(e("a"), e("b"), s = 0)).isNull()
        assertThat(at(e("a"), null)).isNull()
        assertThat(at(e("a"), e("a"))).isNull()
        assertThat(at(e("a"), e("b", podcast = true))).isNull()
        assertThat(at(e("a", kind = "article"), e("b"))).isNull()
        assertThat(at(e("a", album = "X"), e("b", album = "X"))).isNull()
        assertThat(at(e("a", album = "X"), e("b", album = "X"), shuffle = true)).isEqualTo(194.0)
        assertThat(Crossfade.startS(e("a"), e("b"), 12, 30.0, false)).isNull()
        assertThat(Crossfade.fadeIn(0.5f).let { it * it } + Crossfade.fadeOut(0.5f).let { it * it }).isCloseTo(1f, within(0.001f))
    }

    @Test fun `the sleep timer fades and then stops`() {
        val at = Sleep.At(100_000)
        assertThat(SleepRules.step(at, 0, "a", 0.0, 0.0)).isEqualTo(SleepStep(1f, false))
        assertThat(SleepRules.step(at, 94_000, "a", 0.0, 0.0).volume).isCloseTo(0.5f, within(0.01f))
        assertThat(SleepRules.step(at, 100_000, "a", 0.0, 0.0).stop).isTrue()
        assertThat(SleepRules.step(null, 0, "a", 0.0, 0.0).stop).isFalse()
    }

    @Test fun `sleep at the end of the chapter`() {
        val pod = e("p", podcast = true).copy(chapters = listOf(Chapter(0.0, "Intro"), Chapter(60.0, "News")))
        val sleep = SleepRules.endOfChapter(pod, 20.0)
        assertThat(sleep).isEqualTo(Sleep.EndOfChapter("p", 60.0))
        assertThat(SleepRules.step(sleep, 0, "p", 60.1, 200.0).stop).isTrue()
        assertThat(SleepRules.step(sleep, 0, "next", 1.0, 200.0).stop).isTrue()
        assertThat(SleepRules.endOfChapter(pod, 90.0)).isEqualTo(Sleep.EndOfTrack)
        assertThat(SleepRules.endOfChapter(e("a"), 0.0)).isEqualTo(Sleep.EndOfTrack)
    }

    @Test fun `a tone lights its own bar`() {
        val spectrum = SpectrumBands(16)
        val out = FloatArray(16)
        fun tone(hz: Double) = FloatArray(SpectrumBands.SIZE) { (0.8 * sin(2 * PI * hz * it / 44_100)).toFloat() }
        spectrum.levels(tone(100.0), 44_100, out)
        val low = out.indices.maxBy { out[it] }
        spectrum.levels(tone(5000.0), 44_100, out)
        val high = out.indices.maxBy { out[it] }
        assertThat(low).isLessThan(5)
        assertThat(high).isGreaterThan(10)
        spectrum.levels(FloatArray(SpectrumBands.SIZE), 44_100, out)
        assertThat(out.max()).isLessThan(0.05f)
    }

    @Test fun `equaliser gains stay in range and never add volume`() {
        assertThat(Equaliser.PRESETS.values).allMatch { it.size == Equaliser.BANDS.size }
        assertThat(Equaliser.fit(listOf(99f))).hasSize(Equaliser.BANDS.size).startsWith(12f, 0f)
        assertThat(Equaliser.presetOf(Equaliser.PRESETS.getValue("Bass"))).isEqualTo("Bass")
        assertThat(Equaliser.headroomDb(listOf(6f, -3f))).isEqualTo(-6f)
        assertThat(Equaliser.headroomDb(listOf(-6f))).isEqualTo(-0f)
        assertThat(Equaliser.BANDS.indices.map(Equaliser::cutoffHz)).isSorted()
    }
}
