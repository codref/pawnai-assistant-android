package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.recorder.ChunkStatus
import kotlinx.coroutines.launch

/** The Console's recording card: label, elapsed time, chunks and their upload state, Stop / Save chunk. */
@Composable
fun RecordingBar(app: PawnApp, modifier: Modifier = Modifier) {
    val snap by app.recorder.snapshot.collectAsState()
    val s = snap ?: return
    if (!s.recording && s.lastError == null) return
    val scope = rememberCoroutineScope()
    Column(
        modifier.fillMaxWidth().padding(top = 8.dp)
            .border(1.dp, if (s.recording) Pawn.Fault else Pawn.CyanDim, RoundedCornerShape(6.dp))
            .background(Pawn.Panel, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val e = s.elapsedSec.toInt()
                Text(
                    (if (s.recording) "● REC " else "REC done ") + "%02d:%02d".format(e / 60, e % 60) + " · ${s.label}",
                    color = if (s.recording) Pawn.Fault else Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
                val up = s.chunks.count { it.status == ChunkStatus.UPLOADED || it.status == ChunkStatus.QUEUED }
                val local = s.chunks.count { it.status == ChunkStatus.LOCAL }
                Text(
                    "${s.chunks.size} chunks" + (if (up > 0) " · $up uploaded" else "") + (if (local > 0) " · $local on phone" else "") +
                        (if (s.notes > 0) " · ${s.notes} notes" else "") + (if (s.published) " · sent for transcription" else ""),
                    color = Pawn.Text, fontSize = 12.sp,
                )
                s.lastError?.let { Text(it, color = Pawn.Amber, fontSize = 11.sp) }
            }
            if (s.recording) {
                TextButton(onClick = { scope.launch { runCatching { app.recorder.flush() } } }) { Text("save", color = Pawn.Cyan) }
                TextButton(onClick = { scope.launch { runCatching { app.recorder.stop() } } }) { Text("■", color = Pawn.Fault) }
            }
        }
    }
}
