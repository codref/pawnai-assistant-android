package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class LanguageTrackerTest {
    private var t = 0L
    private fun tracker(vararg allowed: Lang) = LanguageTracker(allowed.toList(), now = { t })

    @Test fun autoSticksToTheLastLanguageThenFallsBackToTheDefault() {
        val tr = tracker(Lang.IT, Lang.EN)
        assertThat(tr.prior()).isEqualTo(Lang.IT)
        assertThat(tr.commit(Lang.EN, 0.9)).isEqualTo(Lang.EN)
        t += 60_000
        assertThat(tr.prior()).isEqualTo(Lang.EN)
        t += 121_000
        assertThat(tr.prior()).isEqualTo(Lang.IT)
    }

    @Test fun switchingNeedsConfidenceAndMoreInAConversation() {
        val tr = tracker(Lang.IT, Lang.EN)
        assertThat(tr.commit(Lang.EN, 0.5)).isEqualTo(Lang.IT)
        assertThat(tr.lastKept).isTrue()
        tr.inConversation = { true }
        assertThat(tr.commit(Lang.EN, 0.8)).isEqualTo(Lang.IT)
        assertThat(tr.commit(Lang.EN, 0.9)).isEqualTo(Lang.EN)
        assertThat(tr.commit(Lang.FR, 1.0)).isEqualTo(Lang.EN) // not allowed
    }

    @Test fun lockWinsUntilAuto() {
        val tr = tracker(Lang.IT, Lang.EN, Lang.FR)
        assertThat(tr.setMode("de")).isFalse()
        assertThat(tr.setMode("fr")).isTrue()
        assertThat(tr.commit(Lang.IT, 1.0)).isEqualTo(Lang.FR)
        assertThat(tr.asrPlan()).isEqualTo(Lang.FR to emptyList<Lang>())
        tr.setMode(LanguageControl.AUTO)
        assertThat(tr.asrPlan()).isEqualTo(null to listOf(Lang.IT, Lang.EN, Lang.FR))
    }

    @Test fun shrinkingTheAllowedSetDropsALockOnARemovedLanguage() {
        val tr = tracker(Lang.IT, Lang.EN)
        tr.setMode("en")
        tr.allowed = listOf(Lang.IT)
        assertThat(tr.mode).isEqualTo(LanguageControl.AUTO)
        assertThat(tr.prior()).isEqualTo(Lang.IT)
    }
}
