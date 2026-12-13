package com.pawnai.assistant.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * False while the content is composed but not on screen (a pager page kept ready beside the current one, or
 * one mid-swipe). Continuous animations (the core's clock, blinks, pulses, live waveforms) hold still then, so
 * the pages kept warm for a fast swipe cost no frames.
 */
val LocalMotion = compositionLocalOf { true }
