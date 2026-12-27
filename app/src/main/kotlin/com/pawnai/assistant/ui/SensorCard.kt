package com.pawnai.assistant.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sensors.Mark
import com.pawnai.assistant.sensors.MarkKind
import com.pawnai.assistant.sensors.Motion
import com.pawnai.assistant.ui.hud.HudCard
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Console card while sensor recording is on: motion, today's samples and steps, the last parking spot. */
@Composable
fun SensorCard(app: AppContainer, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val host = app.sensors
    val prefs by host.settings.collectAsStateWithLifecycle()
    val status by host.status.collectAsStateWithLifecycle()
    val hostError by host.error.collectAsStateWithLifecycle()
    val marksVersion by host.marksVersion.collectAsStateWithLifecycle()
    var parking by remember { mutableStateOf<Mark?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(marksVersion, prefs.enabled) {
        parking = withContext(Dispatchers.IO) { runCatching { host.store.marks(MarkKind.PARKING, limit = 1).firstOrNull() }.getOrNull() }
    }
    if (!prefs.enabled && hostError == null) return

    val tone = when {
        hostError != null -> Pawn.Fault
        !status.running -> Pawn.Amber
        status.motion == Motion.VEHICLE -> Pawn.Think
        status.motion == Motion.WALKING -> Pawn.Speak
        else -> Pawn.Cyan
    }
    HudCard(tone, modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
                HudLabel("sensors", color = Pawn.Muted, style = HudType.micro)
                Spacer(Modifier.width(8.dp))
                HudLabel(if (!status.running) "starting" else status.motion.wire + if (status.gps) " · gps" else "", color = tone)
            }
            HudToggle(prefs.enabled, { v -> scope.launch { runCatching { host.setEnabled(v) }.onFailure { error = it.message } } }, on = Pawn.Cyan)
        }
        (error ?: hostError)?.let { HudText(it, color = Pawn.Fault, style = HudType.small) }
        if (status.running && status.locationOff) HudText("location is off on the phone: no positions", color = Pawn.Amber, style = HudType.small)
        HudText(listOfNotNull("${status.samples} samples today", status.steps?.let { "steps $it" }).joinToString(" · "), color = Pawn.Muted, style = HudType.small)
        parking?.let { p ->
            HudText("P · " + (p.address ?: "%.4f, %.4f".format(p.lat, p.lon)) + " · " + hudAgo(p.ts), maxLines = 1, style = HudType.small)
        }
    }
}

private fun hudAgo(ts: Long): String {
    val min = ((System.currentTimeMillis() - ts) / 60_000).coerceAtLeast(0)
    return when {
        min < 60 -> "${min}m ago"
        min < 48 * 60 -> "${min / 60}h ago"
        else -> "${min / 1440}d ago"
    }
}
