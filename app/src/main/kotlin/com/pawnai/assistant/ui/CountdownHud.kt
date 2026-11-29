package com.pawnai.assistant.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.TimerService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.max

/** Live cyberpunk countdown for a [Card.Countdown], preferring live [TimerService] state by id. */
@Composable
fun CountdownHud(
    card: Card.Countdown,
    timers: TimerService?,
    modifier: Modifier = Modifier,
    onTimerClick: ((String) -> Unit)? = null,
) {
    val empty = remember { MutableStateFlow(emptyList<com.pawnai.assistant.sdk.TimerInfo>()) }
    val live by (timers?.timers ?: empty).collectAsState()
    val info = live.firstOrNull { it.id == card.id }
    val fallbackRem = remainingFromCard(card)
    CountdownPanel(
        label = info?.label ?: card.label,
        totalSeconds = info?.totalSeconds ?: card.totalSeconds,
        remainingSeconds = info?.remainingSeconds ?: fallbackRem,
        endsAtMillis = info?.endsAtMillis
            ?: (card.startedAtMillis + card.totalSeconds * 1000L).takeIf { info == null },
        paused = info?.paused == true,
        ringing = info?.ringing == true,
        ended = info == null && fallbackRem <= 0,
        onClick = info?.let { t -> onTimerClick?.let { click -> { click(t.id) } } },
        modifier = modifier,
    )
}

/** Strip of all active timers for Console / Overlay. */
@Composable
fun ActiveTimersBar(
    timers: TimerService,
    modifier: Modifier = Modifier,
    onTimerClick: ((String) -> Unit)? = null,
) {
    val list by timers.timers.collectAsState()
    if (list.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "ACTIVE TIMERS",
            color = Pawn.CyanDim,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            letterSpacing = 3.sp,
        )
        list.forEach { t ->
            CountdownPanel(
                label = t.label,
                totalSeconds = t.totalSeconds,
                remainingSeconds = t.remainingSeconds,
                endsAtMillis = t.endsAtMillis,
                paused = t.paused,
                ringing = t.ringing,
                ended = false,
                onClick = onTimerClick?.let { click -> { click(t.id) } },
            )
        }
    }
}

@Composable
fun CountdownPanel(
    label: String,
    totalSeconds: Int,
    remainingSeconds: Int,
    endsAtMillis: Long? = null,
    paused: Boolean,
    ringing: Boolean,
    ended: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    ringSize: Dp = 44.dp,
    digitSize: TextUnit = 22.sp,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(paused, ringing, ended, endsAtMillis) {
        if (paused || ringing || ended || endsAtMillis == null) return@LaunchedEffect
        while (true) {
            delay(200)
            now = System.currentTimeMillis()
        }
    }

    val rem = when {
        paused || ringing || ended || endsAtMillis == null -> remainingSeconds
        else -> ((endsAtMillis - now) / 1000L).toInt()
    }.coerceAtLeast(0)
    val total = totalSeconds.coerceAtLeast(1)
    val progress = (rem.toFloat() / total).coerceIn(0f, 1f)
    val critical = ringing || (!paused && !ended && rem <= max(3, total / 10))
    val accent = when {
        ringing -> Pawn.Fault
        ended -> Pawn.Muted
        paused -> Pawn.Muted
        critical -> Pawn.Fault
        else -> Pawn.Amber
    }
    val pulsePeriod = when {
        ringing -> 400
        critical -> 700
        paused || ended -> 0
        else -> 1600
    }
    val pulse = if (pulsePeriod > 0) {
        val t = rememberInfiniteTransition(label = "timer-pulse")
        t.animateFloat(
            0.75f, 1f,
            infiniteRepeatable(tween(pulsePeriod, easing = LinearEasing), RepeatMode.Reverse),
            label = "pulse",
        ).value
    } else 1f

    val shape = CutCornerShape(topEnd = 8.dp)
    Row(
        modifier
            .fillMaxWidth()
            .background(Pawn.Panel, shape)
            .border(1.dp, Pawn.CyanDim, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(ringSize)) {
            val stroke = (ringSize * 0.09f).toPx().coerceAtLeast(3f)
            val pad = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = Pawn.CyanDim.copy(alpha = 0.45f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(pad, pad),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = accent.copy(alpha = 0.95f * pulse),
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                topLeft = Offset(pad, pad),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (ringing || critical) {
                drawCircle(accent.copy(alpha = 0.18f * pulse), radius = size.minDimension * 0.28f * pulse)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label.uppercase(),
                color = Pawn.Muted,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 2.sp,
                maxLines = 1,
            )
            Text(
                AndroidTimerService.formatRemain(rem),
                color = accent,
                fontFamily = FontFamily.Monospace,
                fontSize = digitSize,
                letterSpacing = 2.sp,
            )
            val status = when {
                ringing -> "RINGING"
                ended -> "DONE"
                paused -> "PAUSED"
                else -> null
            }
            if (status != null) {
                Text(status, color = accent, fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 2.sp)
            }
        }
        if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            Text("›", color = Pawn.CyanDim, fontSize = 22.sp)
        }
    }
}

private fun remainingFromCard(card: Card.Countdown): Int {
    val elapsed = ((System.currentTimeMillis() - card.startedAtMillis) / 1000L).toInt()
    return (card.totalSeconds - elapsed).coerceAtLeast(0)
}
