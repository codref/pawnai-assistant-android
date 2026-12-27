package com.pawnai.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
import com.pawnai.assistant.ui.hud.Space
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
            digitStyle = HudType.hero,
        )

        HudLabel(when { info.ringing -> "ringing"; info.paused -> "paused"; else -> "running" }, color = when { info.ringing -> Pawn.Fault; info.paused -> Pawn.Muted; else -> Pawn.Speak })
        if (info.ringing) {
            HudButton("Dismiss", Modifier.fillMaxWidth(), danger = true, filled = true, icon = HudIcons.Stop) { scope.launch { timers.dismiss(timerId); onGone() } }
        } else {
            HudButton(
                if (info.paused) "Resume" else "Pause", Modifier.fillMaxWidth(), filled = true,
                icon = if (info.paused) HudIcons.Play else HudIcons.Pause,
            ) { scope.launch { if (info.paused) timers.resume(timerId) else timers.pause(timerId) } }
            SectionHeader("Add or remove time")
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                listOf(-5, -1, 1, 5, 10).forEach { m ->
                    HudButton(if (m > 0) "+$m" else "−${-m}", color = if (m > 0) Pawn.Cyan else Pawn.Amber) {
                        scope.launch { if (m > 0) timers.add(m * 60, timerId) else timers.subtract(-m * 60, timerId) }
                    }
                }
                HudLabel("min", modifier = Modifier.align(Alignment.CenterVertically))
            }
            HudButton("Cancel timer", Modifier.fillMaxWidth(), danger = true, icon = HudIcons.Close) { scope.launch { timers.cancel(timerId); onGone() } }
        }
    }
}
