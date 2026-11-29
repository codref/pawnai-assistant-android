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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.session.SessionState

/** Assistant overlay: a HUD panel at the bottom of the screen over whatever app is open. */
@Composable
fun OverlayScreen(
    state: SessionState,
    turns: List<TurnEntry>,
    onDismiss: () -> Unit,
    onRing: () -> Unit,
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
) {
    val noRipple = remember { MutableInteractionSource() }
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss),
    ) {
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .background(Pawn.Void, CutCornerShape(topStart = 18.dp))
                .border(1.dp, Pawn.CyanDim, CutCornerShape(topStart = 18.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (timers != null) ActiveTimersBar(timers, onTimerClick = onTimerClick)
            turns.takeLast(2).forEach { TurnCard(it, timers, onTimerClick) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Presence(Modifier.size(72.dp).clickable(onClick = onRing), state)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("PAWN", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, fontSize = 20.sp, letterSpacing = 6.sp)
                    Text(
                        if (state == SessionState.Idle) "tap the ring to talk again" else statusLine(state),
                        color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    )
                    val live = when (state) {
                        is SessionState.Listening -> state.partial
                        is SessionState.Thinking -> state.text
                        is SessionState.Speaking -> state.text
                        else -> ""
                    }
                    if (live.isNotEmpty()) Text(live, color = if (state is SessionState.Speaking) Pawn.Speak else Pawn.Text, fontSize = 16.sp)
                }
            }
        }
    }
}
