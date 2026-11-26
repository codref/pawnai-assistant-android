package com.pawnai.assistant.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.access.AccessState

/**
 * Live session state for the console: where audio goes, the wake word, and the full-access countdown.
 * The choices behind these live in Settings; tapping a line opens the page that changes it.
 */
@Composable
fun SessionStatusRow(app: PawnApp, handsFree: Boolean, onAudio: () -> Unit, onHandsFree: () -> Unit) {
    val mode by app.sessionPrefs.mode.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    val info by app.session.info.collectAsState()
    val access by app.access.state.collectAsState()
    Column {
        val conversation = app.audioRoutes.conversational(mode)
        val line = info?.let { (if (it.conversation) "conversation" else "speaker") + " · " + it.route }
            ?: (headset?.let { "headset: ${it.label}" } ?: "no headset") + " → " + if (conversation) "conversation" else "speaker session"
        Text(line, color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onAudio))
        Text(
            if (handsFree) "◉ listening for \"hey pawn\"" else "○ hands-free off",
            color = if (handsFree) Pawn.Speak else Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
            modifier = Modifier.clickable(onClick = onHandsFree),
        )
        when (val a = access) {
            is AccessState.Unlocked -> {
                // Re-read the clock every few seconds so the minutes count down and expiry shows.
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(a) { while (true) { now = System.currentTimeMillis(); app.access.unlocked; kotlinx.coroutines.delay(5_000) } }
                val min = ((a.untilMillis - now) / 60_000 + 1).coerceAtLeast(0)
                FilterChip(selected = true, onClick = { app.access.lock() }, label = { Text("full access · $min min · tap to lock", fontSize = 12.sp) })
            }
            AccessState.Pending -> Text("waiting for unlock on the phone…", color = Pawn.Amber, fontSize = 12.sp)
            AccessState.Locked -> {}
        }
    }
}
