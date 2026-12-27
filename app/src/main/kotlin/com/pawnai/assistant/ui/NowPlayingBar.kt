package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudProgress
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import kotlinx.coroutines.launch

/** The Console's now-playing card: library track or radio station, with transport controls. Hidden when idle. */
@Composable
fun NowPlayingBar(app: AppContainer, modifier: Modifier = Modifier, onOpen: () -> Unit = {}) {
    val st by app.playback.state.collectAsState()
    if (!st.playing) return
    val scope = rememberCoroutineScope()
    val radio = st.source == PlaybackSource.RADIO
    Column(
        modifier.fillMaxWidth().padding(top = 8.dp)
            .border(1.dp, Pawn.CyanDim, RoundedCornerShape(6.dp))
            .background(Pawn.Panel, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Tap the titles for the full Player page (also a swipe right from the Console).
            Column(Modifier.weight(1f).clickable(onClick = onOpen)) {
                HudText((if (radio) "RADIO" else "LIBRARY") +
                        (if (!radio && st.total > 1) " · ${st.index + 1}/${st.total}" else "") +
                        (if (st.ducked) " · ducked" else "") + (if (st.waiting) " · waiting" else if (st.paused) " · paused" else "") + "  ›", color = Pawn.Muted, style = HudType.micro)
                HudText(st.title.ifEmpty { "…" }, maxLines = 1)
                val sub = if (radio) st.nowPlaying else listOf(st.artist, st.collection).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) HudText(sub, color = Pawn.Muted, maxLines = 1, style = HudType.small)
                if (st.error.isNotBlank()) HudText(st.error, color = Pawn.Fault, style = HudType.small)
            }
            if (!radio) HudButton("⏮", quiet = true) { scope.launch { app.playback.prev() } }
            HudButton(if (st.paused) "▶" else "❚❚", quiet = true) { scope.launch { if (st.paused) app.playback.resume() else app.playback.pause() } }
            if (!radio) HudButton("⏭", quiet = true) { scope.launch { app.playback.next() } }
            HudButton("■", color = Pawn.Amber, quiet = true) { scope.launch { app.playback.stop() } }
        }
        if (!radio && st.durationS > 0) {
            HudProgress(progress = { (st.positionS / st.durationS).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), color = Pawn.Cyan)
        }
    }
}
