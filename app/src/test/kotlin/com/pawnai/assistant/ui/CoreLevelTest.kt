package com.pawnai.assistant.ui

import com.pawnai.assistant.session.coreLevel
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class CoreLevelTest {
    @Test fun mapsDbfsToZeroOneQuantized() {
        assertThat(coreLevel(-120.0)).isEqualTo(0f)
        assertThat(coreLevel(-60.0)).isEqualTo(0f)
        assertThat(coreLevel(-35.0)).isEqualTo(0.5f)
        assertThat(coreLevel(0.0)).isEqualTo(1f)
    }
}
