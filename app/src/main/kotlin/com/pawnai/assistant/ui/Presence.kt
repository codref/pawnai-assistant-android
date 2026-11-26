package com.pawnai.assistant.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import com.pawnai.assistant.session.SessionState

fun statusLine(session: SessionState): String = when (session) {
    SessionState.Idle -> "idle"
    is SessionState.Listening -> (if (session.followUp) "follow-up · " else "") + if (session.hearing) "hearing…" else "listening…"
    is SessionState.Thinking -> "thinking…"
    is SessionState.Speaking -> "speaking · talk to interrupt"
    SessionState.Paused -> "paused · on a call"
}

/** Placeholder presence: a breathing ring coloured by session state (HUD palette). Full presence.js port later. */
@Composable
fun Presence(modifier: Modifier, session: SessionState) {
    val (color, period) = when (session) {
        SessionState.Idle -> Pawn.Cyan to 1800
        is SessionState.Listening -> (if (session.hearing) Pawn.Amber else Pawn.Cyan) to 500
        is SessionState.Thinking -> Pawn.Think to 350
        is SessionState.Speaking -> Pawn.Speak to 600
        SessionState.Paused -> Pawn.Cyan to 3000
    }
    val t = rememberInfiniteTransition(label = "presence")
    val pulse by t.animateFloat(0.7f, 1f, infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            drawCircle(Pawn.CyanDim, radius = r, style = Stroke(2f))
            drawCircle(color, radius = r * pulse * 0.8f, style = Stroke(4f))
            drawCircle(color.copy(alpha = 0.25f), radius = r * pulse * 0.45f, center = Offset(size.width / 2, size.height / 2))
        }
    }
}
