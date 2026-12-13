package com.pawnai.assistant.ui

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.SessionState
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class CoreGesturesTest {
    private val idle = SessionState.Idle
    private val speaking = SessionState.Speaking("ciao")
    private val thinking = SessionState.Thinking("che ore sono")
    private val listening = SessionState.Listening()

    @Test fun tapStartsWhenIdleInterruptsWhileTalkingAndIsIgnoredWhileThinking() {
        assertThat(coreAction(CoreGesture.TAP, idle, stage = false)).isEqualTo(CoreAction.START)
        assertThat(coreAction(CoreGesture.TAP, speaking, stage = true)).isEqualTo(CoreAction.INTERRUPT)
        assertThat(coreAction(CoreGesture.TAP, listening, stage = true)).isEqualTo(CoreAction.INTERRUPT)
        assertThat(coreAction(CoreGesture.TAP, thinking, stage = true)).isEqualTo(CoreAction.NONE)
        assertThat(coreAction(CoreGesture.TAP, SessionState.Paused, stage = true)).isEqualTo(CoreAction.NONE)
    }

    @Test fun longPressTogglesHandsFreeWhenIdleAndEndsASession() {
        assertThat(coreAction(CoreGesture.LONG_PRESS, idle, stage = true)).isEqualTo(CoreAction.TOGGLE_HANDS_FREE)
        assertThat(coreAction(CoreGesture.LONG_PRESS, thinking, stage = true)).isEqualTo(CoreAction.END)
    }

    @Test fun swipeDownHushesAReplyOtherwiseSwitchesLayout() {
        assertThat(coreAction(CoreGesture.SWIPE_DOWN, speaking, stage = true)).isEqualTo(CoreAction.INTERRUPT)
        assertThat(coreAction(CoreGesture.SWIPE_DOWN, idle, stage = true)).isEqualTo(CoreAction.COLLAPSE)
        assertThat(coreAction(CoreGesture.SWIPE_DOWN, idle, stage = false)).isEqualTo(CoreAction.EXPAND)
    }

    @Test fun languageCycleMatchesTheLanguageButtonBothWays() {
        val langs = listOf(Lang.IT, Lang.EN)
        assertThat(cycleLang(langs, Lang.IT, locked = false)).isEqualTo(Lang.IT)
        assertThat(cycleLang(langs, Lang.IT, locked = true)).isEqualTo(Lang.EN)
        assertThat(cycleLang(langs, Lang.EN, locked = true)).isNull()
        assertThat(cycleLang(langs, Lang.IT, locked = false, forward = false)).isEqualTo(Lang.EN)
        assertThat(cycleLang(langs, Lang.EN, locked = true, forward = false)).isEqualTo(Lang.IT)
        assertThat(cycleLang(langs, Lang.IT, locked = true, forward = false)).isNull()
    }
}
