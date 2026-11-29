package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.sdk.TimerService
import kotlinx.coroutines.launch

/**
 * Full-screen timer controls: pause/resume, +/- minutes, cancel, dismiss when ringing.
 * Cyberpunk panels only — no decorative Material cards.
 */
@Composable
fun TimerDetailScreen(
    timerId: String,
    timers: TimerService,
    onGone: () -> Unit,
) {
    val list by timers.timers.collectAsState()
    val info = list.firstOrNull { it.id == timerId }
    val scope = rememberCoroutineScope()

    LaunchedEffect(info == null) {
        if (info == null) onGone()
    }
    if (info == null) return

    val shape = CutCornerShape(topEnd = 12.dp)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CountdownPanel(
            label = info.label,
            totalSeconds = info.totalSeconds,
            remainingSeconds = info.remainingSeconds,
            endsAtMillis = info.endsAtMillis,
            paused = info.paused,
            ringing = info.ringing,
            ended = false,
            ringSize = 88.dp,
            digitSize = 36.sp,
        )

        Text(
            when {
                info.ringing -> "RINGING"
                info.paused -> "PAUSED"
                else -> "RUNNING"
            },
            color = when {
                info.ringing -> Pawn.Fault
                info.paused -> Pawn.Muted
                else -> Pawn.Speak
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            letterSpacing = 3.sp,
        )

        if (info.ringing) {
            ActionPanel(
                label = "DISMISS",
                color = Pawn.Fault,
                shape = shape,
                onClick = { scope.launch { timers.dismiss(timerId); onGone() } },
            )
        } else {
            ActionPanel(
                label = if (info.paused) "RESUME" else "PAUSE",
                color = Pawn.Cyan,
                shape = shape,
                onClick = {
                    scope.launch {
                        if (info.paused) timers.resume(timerId) else timers.pause(timerId)
                    }
                },
            )

            SectionLabel("ADD TIME")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "+1M", 5 to "+5M", 10 to "+10M").forEach { (m, label) ->
                    FilterChip(
                        selected = false,
                        onClick = { scope.launch { timers.add(m * 60, timerId) } },
                        label = { Text(label, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp) },
                    )
                }
            }

            SectionLabel("REMOVE TIME")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "−1M", 5 to "−5M").forEach { (m, label) ->
                    FilterChip(
                        selected = false,
                        onClick = { scope.launch { timers.subtract(m * 60, timerId) } },
                        label = { Text(label, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            ActionPanel(
                label = "CANCEL TIMER",
                color = Pawn.Fault,
                shape = shape,
                onClick = { scope.launch { timers.cancel(timerId); onGone() } },
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        color = Pawn.CyanDim,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 3.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun ActionPanel(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    shape: CutCornerShape,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Pawn.Panel, shape)
            .border(1.dp, color.copy(alpha = 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            label,
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            letterSpacing = 3.sp,
        )
    }
}
