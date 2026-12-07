package com.pawnai.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.recorder.TakeRecord
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Every take recorded on this phone, newest first: when, how long, where its chunks went, and the way to
 * its transcript. Delete forgets a take and removes its audio from the phone (not from S3).
 */
@Composable
fun TakeHistoryScreen(app: PawnApp, onTranscript: (String) -> Unit) {
    val takes by app.recorder.history.takes.collectAsStateWithLifecycle()
    val canTranscript = app.recorderSettings.config().hasS3() && app.brain.server.configured
    val total = takes.sumOf { it.durationSec }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            HudLabel(
                if (takes.isEmpty()) "no takes yet · ● REC on the Console starts one"
                else "${takes.size} take${if (takes.size == 1) "" else "s"} · ${hudClock(total)} recorded",
                size = 11.sp, modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        items(takes, key = { it.sessionId }) { t -> TakeRow(app, t, canTranscript, onTranscript) }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

private val WHEN = SimpleDateFormat("EEE d MMM · HH:mm", Locale.getDefault())

@Composable
private fun TakeRow(app: PawnApp, t: TakeRecord, canTranscript: Boolean, onTranscript: (String) -> Unit) {
    val files = remember(t.sessionId, t.chunks, t.recording) { app.recorder.history.audioFiles(t) }
    val accent = when {
        t.recording -> Pawn.Rec
        t.lastError != null || t.interrupted -> Pawn.Amber
        t.published -> Pawn.Speak
        else -> Pawn.CyanDim
    }
    HudCard(accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.label, color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            when {
                t.recording -> Badge("rec", Pawn.Rec)
                t.interrupted -> Badge("interrupted", Pawn.Amber)
                t.published -> Badge("sent", Pawn.Speak)
            }
            if (t.live) { Spacer(Modifier.width(4.dp)); Badge("live", Pawn.Think) }
        }
        HudLabel("${WHEN.format(Date(t.startedAt))} · ${hudClock(t.durationSec)}", color = Pawn.Text, size = 10.sp)
        HudLabel(
            listOfNotNull(
                "${t.chunks} chunk${if (t.chunks == 1) "" else "s"}",
                t.uploaded.takeIf { it > 0 }?.let { "$it uploaded" },
                files.size.takeIf { it > 0 }?.let { "$it on phone (${mb(files.sumOf { f -> f.length() })})" },
                t.notes.takeIf { it > 0 }?.let { "$it notes" },
                t.gain.ifBlank { null }?.let { "gain $it" },
            ).joinToString(" · "),
            size = 10.sp,
        )
        t.lastError?.let { Text(it, color = Pawn.Amber, fontSize = 11.sp, maxLines = 2) }
        if (!t.recording) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (canTranscript && t.uploaded > 0) HudButton("transcript ›") { onTranscript(t.label) }
                Spacer(Modifier.weight(1f))
                ConfirmDelete(files.isNotEmpty()) { app.recorder.history.remove(t.sessionId, deleteAudio = true) }
            }
        }
    }
}

@Composable
private fun ConfirmDelete(hasAudio: Boolean, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }
    HudButton(if (!confirm) "delete" else if (hasAudio) "delete audio too?" else "forget it?", danger = true) {
        if (confirm) { confirm = false; onDelete() } else confirm = true
    }
}

private fun mb(bytes: Long) = if (bytes < 1_000_000) "${bytes / 1000} kB" else "%.1f MB".format(bytes / 1e6)
