package com.pawnai.assistant.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.hud.Pawn
import kotlin.math.abs

/** What the user did on the presence core. */
enum class CoreGesture { TAP, DOUBLE_TAP, LONG_PRESS, SWIPE_LEFT, SWIPE_RIGHT, SWIPE_UP, SWIPE_DOWN }

/** What the app does about it. */
enum class CoreAction {
    NONE,
    /** Start a voice session. */
    START,
    /** Headset-button tap: stop the reply and listen (push-to-talk while a conversation waits). */
    INTERRUPT,
    /** End the session at once. */
    END,
    /** Read the last answer out again. */
    REPEAT,
    TOGGLE_HANDS_FREE,
    LANG_NEXT,
    LANG_PREV,
    OPEN_CHAT,
    /** Leave the centred stage for the compact console. */
    COLLAPSE,
    /** Back to the centred stage from the compact console. */
    EXPAND,
}

/**
 * The gesture map. Destructive things need a deliberate gesture: a plain tap never ends a session
 * (long press does), and taps while Pawn is thinking are ignored.
 */
fun coreAction(g: CoreGesture, state: SessionState, stage: Boolean): CoreAction {
    val idle = state == SessionState.Idle
    return when (g) {
        CoreGesture.TAP -> when (state) {
            SessionState.Idle -> CoreAction.START
            is SessionState.Speaking, is SessionState.Listening -> CoreAction.INTERRUPT
            is SessionState.Thinking, SessionState.Paused -> CoreAction.NONE
        }
        CoreGesture.DOUBLE_TAP -> CoreAction.REPEAT
        CoreGesture.LONG_PRESS -> if (idle) CoreAction.TOGGLE_HANDS_FREE else CoreAction.END
        CoreGesture.SWIPE_LEFT -> CoreAction.LANG_PREV
        CoreGesture.SWIPE_RIGHT -> CoreAction.LANG_NEXT
        CoreGesture.SWIPE_UP -> CoreAction.OPEN_CHAT
        CoreGesture.SWIPE_DOWN -> when {
            state is SessionState.Speaking -> CoreAction.INTERRUPT // hush
            stage -> CoreAction.COLLAPSE
            else -> CoreAction.EXPAND
        }
    }
}

/**
 * The language cycle of the console's language button: auto → each language locked → auto.
 * Null = auto. [forward] = false walks it backwards.
 */
fun cycleLang(languages: List<Lang>, lang: Lang, locked: Boolean, forward: Boolean = true): Lang? = when {
    languages.isEmpty() -> null
    forward -> if (!locked) languages.first() else languages.getOrNull(languages.indexOf(lang) + 1)
    !locked -> languages.last()
    else -> languages.getOrNull(languages.indexOf(lang) - 1)
}

/**
 * Taps, long press and swipes on one element. Swipes need ~48 dp of travel. With [sideSwipes] off only
 * vertical drags are claimed, so a horizontal drag that starts on the element still moves the pager.
 */
fun Modifier.coreGestures(sideSwipes: Boolean = true, onGesture: (CoreGesture) -> Unit): Modifier = this
    .pointerInput(onGesture) {
        detectTapGestures(
            onTap = { onGesture(CoreGesture.TAP) },
            onDoubleTap = { onGesture(CoreGesture.DOUBLE_TAP) },
            onLongPress = { onGesture(CoreGesture.LONG_PRESS) },
        )
    }
    .pointerInput(onGesture, sideSwipes) {
        val min = 48.dp.toPx()
        if (!sideSwipes) {
            var dy = 0f
            detectVerticalDragGestures(
                onDragStart = { dy = 0f },
                onDragEnd = { if (abs(dy) > min) onGesture(if (dy > 0) CoreGesture.SWIPE_DOWN else CoreGesture.SWIPE_UP) },
            ) { change, drag -> change.consume(); dy += drag }
            return@pointerInput
        }
        var total = Offset.Zero
        detectDragGestures(
            onDragStart = { total = Offset.Zero },
            onDragEnd = {
                val (dx, dy) = total
                when {
                    abs(dx) >= abs(dy) && abs(dx) > min -> onGesture(if (dx > 0) CoreGesture.SWIPE_RIGHT else CoreGesture.SWIPE_LEFT)
                    abs(dy) > abs(dx) && abs(dy) > min -> onGesture(if (dy > 0) CoreGesture.SWIPE_DOWN else CoreGesture.SWIPE_UP)
                }
            },
        ) { change, drag -> change.consume(); total += drag }
    }
