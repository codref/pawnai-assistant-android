package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.recorder.ChunkInfo
import com.pawnai.assistant.recorder.ChunkStatus
import kotlinx.coroutines.launch

/**
 * The Console's recording card: `● REC` clock, session name, live waveform, the chunk pipeline (one cell
 * per chunk, coloured by where it is), save / note / stop, and for a live take the transcript as it
 * comes back. Stays after the take ends until dismissed.
 */
@Composable
fun RecordingCard(app: PawnApp, onTranscript: (String) -> Unit, modifier: Modifier = Modifier) {
    val snap by app.recorder.snapshot.collectAsStateWithLifecycle()
    val s = snap ?: return
    val scope = rememberCoroutineScope()
    val accent = when {
        s.recording -> Pawn.Rec
        s.lastError != null -> Pawn.Amber
        else -> Pawn.CyanDim
    }
    var noting by remember(s.sessionId) { mutableStateOf(false) }
    var note by remember(s.sessionId) { mutableStateOf("") }
    var confirmStop by remember(s.sessionId) { mutableStateOf(false) }
    var showTranscript by rememberSaveable(s.sessionId) { mutableStateOf(true) }
    val queued = s.chunks.count { it.status == ChunkStatus.QUEUED }
    val canTranscript = app.recorderSettings.config().hasS3() && app.brain.server.configured

    HudCard(accent, modifier.padding(top = 8.dp)) {
        // -- header: ● REC 03:12 · name · LIVE
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (s.recording) {
                Box(Modifier.size(8.dp).alpha(rememberBlink()).background(Pawn.Rec, HudTinyShape))
                Spacer(Modifier.width(6.dp))
            }
            HudLabel(
                (if (s.recording) "rec " else "take ") + hudClock(s.elapsedSec),
                color = if (s.recording) Pawn.Rec else Pawn.Muted, size = 12.sp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                s.label, color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (s.live) Badge("live ${s.chunkSeconds}s", Pawn.Think)
            if (!s.recording) {
                Spacer(Modifier.width(6.dp))
                Text("✕", color = Pawn.Muted, fontSize = 16.sp, modifier = Modifier.clickable { app.recorder.dismiss() }.padding(4.dp))
            }
        }
        if (s.recording) {
            Spacer(Modifier.height(6.dp))
            Waveform(app.recorder.meter, Pawn.Rec)
            GainKnob(app.recorder.gain, Pawn.Rec)
        }
        // -- chunk pipeline
        Spacer(Modifier.height(6.dp))
        ChunkStrip(s.chunks, s.recording)
        val sent = s.chunks.count { it.status == ChunkStatus.UPLOADED || it.status == ChunkStatus.QUEUED }
        val local = s.chunks.count { it.status == ChunkStatus.LOCAL }
        HudLabel(
            listOfNotNull(
                "${s.chunks.size} chunk${if (s.chunks.size == 1) "" else "s"}",
                sent.takeIf { it > 0 }?.let { "$it sent" },
                local.takeIf { it > 0 }?.let { "$it on phone" },
                s.notes.takeIf { it > 0 }?.let { "$it notes" },
                "sent for transcription".takeIf { s.published },
            ).joinToString(" · "),
            color = Pawn.Text, size = 10.sp, modifier = Modifier.padding(top = 3.dp),
        )
        s.lastError?.let { Text(it, color = Pawn.Amber, fontSize = 11.sp) }

        // -- actions
        if (s.recording) {
            Spacer(Modifier.height(6.dp))
            if (noting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HudField(note, { note = it }, "note at ${hudClock(s.elapsedSec)}", Modifier.weight(1f)) {
                        val t = note.trim()
                        if (t.isNotEmpty()) scope.launch { runCatching { app.recorder.note(t) } }
                        note = ""; noting = false
                    }
                    Spacer(Modifier.width(6.dp))
                    HudButton("✕", color = Pawn.Muted) { note = ""; noting = false }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudButton("⇪ save chunk") { scope.launch { runCatching { app.recorder.flush() } } }
                    HudButton("✎ note") { noting = true }
                    Spacer(Modifier.weight(1f))
                    HudButton(if (confirmStop) "stop?" else "■ stop", danger = true) {
                        if (s.elapsedSec < 60 || confirmStop) scope.launch { runCatching { app.recorder.stop() } }
                        else confirmStop = true
                    }
                }
            }
        }

        // -- transcript
        if (s.live && canTranscript) {
            val following = s.recording || (s.published && pendingChunks(queued, app.transcripts.view(s.label).value) > 0)
            FollowTranscript(app, s.label, following)
            val view by app.transcripts.view(s.label).collectAsStateWithLifecycle()
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showTranscript = !showTranscript }) {
                HudLabel((if (showTranscript) "▾ " else "▸ ") + "transcript · ${view.turns.size}", color = Pawn.Think, size = 10.sp, modifier = Modifier.weight(1f))
                HudLabel("open ›", color = Pawn.Cyan, size = 10.sp, modifier = Modifier.clickable { onTranscript(s.label) }.padding(4.dp))
            }
            if (showTranscript) TranscriptLines(view, maxTurns = 4, pending = pendingChunks(queued, view), modifier = Modifier.padding(top = 2.dp))
        } else if (!s.recording && s.published && canTranscript) {
            Spacer(Modifier.height(6.dp))
            HudButton("view transcript ›") { onTranscript(s.label) }
        }
    }
}

/** One cell per chunk, newest right; the last 24 shown. */
@Composable
private fun ChunkStrip(chunks: List<ChunkInfo>, recording: Boolean) {
    val shown = chunks.takeLast(24)
    val blink = rememberBlink(700)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (chunks.size > shown.size) HudLabel("+${chunks.size - shown.size}", size = 9.sp)
        shown.forEach { c ->
            val color = chunkColor(c.status)
            Box(
                Modifier.size(width = 10.dp, height = 8.dp)
                    .alpha(if (c.status == ChunkStatus.UPLOADING || c.status == ChunkStatus.SAVING) blink else 1f)
                    .background(color.copy(alpha = 0.7f), HudTinyShape),
            )
        }
        if (recording) Box(Modifier.size(width = 10.dp, height = 8.dp).border(1.dp, Pawn.Rec.copy(alpha = 0.7f), HudTinyShape))
    }
}

private fun chunkColor(s: ChunkStatus): Color = when (s) {
    ChunkStatus.SAVING -> Pawn.Muted
    ChunkStatus.UPLOADING -> Pawn.Cyan
    ChunkStatus.UPLOADED -> Pawn.Cyan
    ChunkStatus.QUEUED -> Pawn.Speak
    ChunkStatus.FAILED -> Pawn.Fault
    ChunkStatus.LOCAL -> Pawn.Amber
}

@Composable
fun Badge(text: String, color: Color) {
    Box(Modifier.border(1.dp, color, HudTinyShape).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text(text.uppercase(), color = color, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.sp)
    }
}

/** A one-line HUD text field (monospace, sunken) that submits on IME done. */
@Composable
fun HudField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onDone: () -> Unit,
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
        cursorBrush = SolidColor(Pawn.Cyan),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier,
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().background(Pawn.Well, HudSmallShape).border(1.dp, Pawn.CyanDim, HudSmallShape)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            ) {
                if (value.isEmpty()) Text(placeholder, color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                inner()
            }
        },
    )
}
