package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.session.CoreCue
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.hud.HudOverlayShape
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.NeonTitle
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.neonGlow
import com.pawnai.assistant.ui.hud.scanlines
import kotlinx.coroutines.flow.Flow

/**
 * Assistant overlay: a HUD panel at the bottom of the screen over whatever app is open. The turns
 * scroll inside the panel when they don't fit (long answers); the ring row stays pinned below them.
 * [onActivity] fires while the user scrolls, so the caller can hold the overlay open while they read.
 */
@Composable
fun OverlayScreen(
    state: SessionState,
    turns: List<TurnEntry>,
    onDismiss: () -> Unit,
    onRing: () -> Unit,
    timers: TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
    onActivity: () -> Unit = {},
    level: () -> Float = { 0f },
    cues: Flow<CoreCue>? = null,
    /** Gestures on the core; null = a tap calls [onRing]. */
    onCoreGesture: ((CoreGesture) -> Unit)? = null,
) {
    val noRipple = remember { MutableInteractionSource() }
    val scroll = rememberScrollState()
    val shown = turns.takeLast(2)
    var lastTop by remember { mutableIntStateOf(0) }
    // A new answer: bring the start of it into view (not the end of a long message).
    LaunchedEffect(shown.lastOrNull()?.atMillis, lastTop) { scroll.animateScrollTo(lastTop) }
    LaunchedEffect(scroll.isScrollInProgress) { if (scroll.isScrollInProgress) onActivity() }
    Box(
        Modifier.fillMaxSize()
            .background(Pawn.Void.copy(alpha = 0.45f))
            .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss),
    ) {
        Column(
            Modifier.align(Alignment.BottomCenter)
                .statusBarsPadding()
                .padding(top = 24.dp)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .background(Pawn.Void, HudOverlayShape)
                .border(1.dp, Pawn.CyanDim, HudOverlayShape)
                .neonGlow(Pawn.Cyan.copy(alpha = 0.35f), HudOverlayShape, 6.dp)
                .scanlines(0.02f)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (timers != null) ActiveTimersBar(timers, onTimerClick = onTimerClick)
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                shown.forEachIndexed { i, t ->
                    val last = i == shown.lastIndex
                    Box(if (last) Modifier.onGloballyPositioned { lastTop = it.positionInParent().y.toInt() } else Modifier) {
                        TurnCard(t, timers, onTimerClick)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PawnCore(Modifier.size(72.dp), state, level, cues, onCoreGesture ?: { if (it == CoreGesture.TAP) onRing() })
                Spacer(Modifier.width(16.dp))
                Column {
                    NeonTitle("PAWN", style = HudType.display)
                    HudText(if (state == SessionState.Idle) "tap the ring to talk again" else statusLine(state), color = Pawn.Muted, style = HudType.small)
                    val live = when (state) {
                        is SessionState.Listening -> state.partial
                        is SessionState.Thinking -> state.text
                        is SessionState.Speaking -> state.text
                        else -> ""
                    }
                    if (live.isNotEmpty()) HudText(live, color = if (state is SessionState.Speaking) Pawn.Speak else Pawn.Text, style = HudType.lead)
                }
            }
        }
    }
}
