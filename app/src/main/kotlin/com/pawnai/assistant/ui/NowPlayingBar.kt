package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.PlaybackSource
import kotlinx.coroutines.launch

/** The Console's now-playing card: library track or radio station, with transport controls. Hidden when idle. */
@Composable
fun NowPlayingBar(app: PawnApp, modifier: Modifier = Modifier, onOpen: () -> Unit = {}) {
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
                Text(
                    (if (radio) "RADIO" else "LIBRARY") +
                        (if (!radio && st.total > 1) " · ${st.index + 1}/${st.total}" else "") +
                        (if (st.ducked) " · ducked" else "") + (if (st.waiting) " · waiting" else if (st.paused) " · paused" else "") + "  ›",
                    color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 2.sp,
                )
                Text(st.title.ifEmpty { "…" }, color = Pawn.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = if (radio) st.nowPlaying else listOf(st.artist, st.collection).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, color = Pawn.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (st.error.isNotBlank()) Text(st.error, color = Pawn.Fault, fontSize = 11.sp)
            }
            if (!radio) TextButton(onClick = { scope.launch { app.playback.prev() } }) { Text("⏮", color = Pawn.Cyan) }
            TextButton(onClick = { scope.launch { if (st.paused) app.playback.resume() else app.playback.pause() } }) {
                Text(if (st.paused) "▶" else "❚❚", color = Pawn.Cyan)
            }
            if (!radio) TextButton(onClick = { scope.launch { app.playback.next() } }) { Text("⏭", color = Pawn.Cyan) }
            TextButton(onClick = { scope.launch { app.playback.stop() } }) { Text("■", color = Pawn.Amber) }
        }
        if (!radio && st.durationS > 0) {
            LinearProgressIndicator(
                progress = { (st.positionS / st.durationS).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                color = Pawn.Cyan, trackColor = Pawn.CyanDim,
            )
        }
    }
}
