package com.pawnai.assistant.recorder

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

class GainTest {
    /** A 40 ms frame with a constant peak [amp] (0..1). */
    private fun frame(amp: Float) = ShortArray(640) { i -> ((if (i % 2 == 0) 1 else -1) * amp * 32767).toInt().toShort() }

    @Test fun manualGainIsApplied() {
        val g = InputGain(GainSetting(auto = false, db = 20f))
        val out = g.process(frame(0.01f))
        assertThat(SoftGain.peak(out)).isCloseTo(0.1f, within(0.002f))
        assertThat(g.appliedDb.value).isEqualTo(20f)
    }

    @Test fun softKneeNeverClips() {
        val out = SoftGain.apply(frame(0.9f), 30f)
        assertThat(out.maxOf { it.toInt() }).isLessThanOrEqualTo(32767)
        assertThat(out.minOf { it.toInt() }).isGreaterThanOrEqualTo(-32767)
    }

    @Test fun autoClimbsToBringAQuietVoiceToTheTarget() {
        val g = InputGain(GainSetting(auto = true, db = 30f))
        // -40 dBFS voice: wants +31 dB, limited by the 30 dB ceiling.
        repeat(400) { g.process(frame(0.01f)) }
        assertThat(g.appliedDb.value).isEqualTo(30f)
    }

    @Test fun autoStopsAtTheLevelThatReachesTheTarget() {
        val g = InputGain(GainSetting(auto = true, db = 30f))
        // -29 dBFS voice → +20 dB brings it to -9 dBFS.
        repeat(400) { g.process(frame(0.0355f)) }
        assertThat(g.appliedDb.value).isCloseTo(20f, within(0.6f))
    }

    @Test fun autoDropsFastOnALoudSoundAndHolds() {
        val g = InputGain(GainSetting(auto = true, db = 24f))
        repeat(300) { g.process(frame(0.005f)) }
        assertThat(g.appliedDb.value).isEqualTo(24f)
        repeat(5) { g.process(frame(0.5f)) } // -6 dBFS: no gain wanted
        assertThat(g.appliedDb.value).isEqualTo(0f)
        repeat(20) { g.process(frame(0.005f)) } // still holding
        assertThat(g.appliedDb.value).isEqualTo(0f)
    }

    @Test fun silenceDoesNotMoveTheGain() {
        val g = InputGain(GainSetting(auto = true, db = 20f))
        val start = g.appliedDb.value
        repeat(500) { g.process(frame(0.001f)) }
        assertThat(g.appliedDb.value).isEqualTo(start)
    }

    @Test fun loweringTheCeilingLiveCapsTheGain() {
        val g = InputGain(GainSetting(auto = true, db = 30f))
        repeat(400) { g.process(frame(0.01f)) }
        g.update { it.copy(db = 10f) }
        assertThat(g.appliedDb.value).isEqualTo(10f)
        g.process(frame(0.01f))
        assertThat(g.appliedDb.value).isEqualTo(10f)
    }
}
