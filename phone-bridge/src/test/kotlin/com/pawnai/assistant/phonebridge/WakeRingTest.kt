package com.pawnai.assistant.phonebridge

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class WakeRingTest {
    @Test fun keepsTheNewestSamplesInOrder() {
        val ring = WakeRing(capacity = 5)
        ring.add(shortArrayOf(1, 2, 3))
        assertThat(ring.snapshot()).containsExactly(1, 2, 3)
        ring.add(shortArrayOf(4, 5, 6, 7))
        assertThat(ring.snapshot()).containsExactly(3, 4, 5, 6, 7)
        ring.add(shortArrayOf(8, 9, 0), n = 2)
        assertThat(ring.snapshot()).containsExactly(5, 6, 7, 8, 9)
        ring.clear()
        assertThat(ring.snapshot()).isEmpty()
    }
}
