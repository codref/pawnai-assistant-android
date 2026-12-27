package com.pawnai.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.recorder.ChunkStatus
import com.pawnai.assistant.recording.TranscriptView
import com.pawnai.assistant.skills.pawn.TranscriptTurn
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.hudClock
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val SPEAKER_COLORS = listOf(Pawn.Cyan, Pawn.Think, Pawn.Speak, Pawn.Amber, Pawn.Text)

private fun speakerColor(label: String): Color {
    val n = label.substringAfterLast('_').toIntOrNull() ?: label.hashCode()
    return SPEAKER_COLORS[Math.floorMod(n, SPEAKER_COLORS.size)]
}

private fun speakerTag(t: TranscriptTurn) = t.speaker ?: ("S" + (t.label.substringAfterLast('_').toIntOrNull() ?: t.label))

/**
 * Keeps [session]'s transcript fresh while this is composed and the app is in the foreground: polls, and
 * reads at once when the take queues another chunk.
 */
@Composable
fun FollowTranscript(app: AppContainer, session: String, active: Boolean) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(session, active) {
        if (session.isEmpty()) return@LaunchedEffect
        if (!active) { app.transcripts.refresh(session); return@LaunchedEffect }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val queued = app.recorder.snapshot.map { s -> s?.chunks?.count { it.status == ChunkStatus.QUEUED } ?: 0 }.distinctUntilChanged()
            app.transcripts.follow(session, queued)
        }
    }
}

/** The transcript's last [maxTurns] turns (all when null), speaker-tagged, newest at the bottom. */
@Composable
fun TranscriptLines(view: TranscriptView, maxTurns: Int? = null, pending: Int = 0, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val turns = if (maxTurns == null) view.turns else view.turns.takeLast(maxTurns)
        if (maxTurns != null && view.turns.size > maxTurns) HudLabel("… ${view.turns.size - maxTurns} earlier turns", style = HudType.micro)
        turns.forEach { TurnLine(it) }
        TranscriptFooter(view, pending)
    }
}

@Composable
private fun TurnLine(t: TranscriptTurn) {
    Row(verticalAlignment = Alignment.Top) {
        HudText("[${hudClock(t.start)}] ${speakerTag(t)}", color = speakerColor(t.label), modifier = Modifier.width(96.dp), style = HudType.small)
        HudText(t.text, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TranscriptFooter(view: TranscriptView, pending: Int) {
    val parts = buildList {
        if (pending > 0) add("⧗ $pending chunk${if (pending > 1) "s" else ""} transcribing")
        if (view.turns.isEmpty() && pending == 0 && view.error == null) add(if (view.loading) "reading…" else "no transcript yet")
        if (view.loading && view.turns.isNotEmpty()) add("updating")
    }
    if (parts.isNotEmpty()) HudLabel(parts.joinToString(" · "), color = Pawn.Think, style = HudType.micro)
    view.error?.let { HudText("transcript: $it", color = Pawn.Amber, style = HudType.small) }
}

/** Chunks sent for transcription that the server hasn't transcribed yet. */
fun pendingChunks(queued: Int, view: TranscriptView) = (queued - view.files).coerceAtLeast(0)

/** Full-screen transcript of one session (from the recording card). */
@Composable
fun TranscriptScreen(app: AppContainer, session: String) {
    val snap by app.recorder.snapshot.collectAsStateWithLifecycle()
    val live = snap?.let { it.label == session && it.recording && it.live } == true
    FollowTranscript(app, session, live)
    val view by app.transcripts.view(session).collectAsStateWithLifecycle()
    val queued = snap?.takeIf { it.label == session }?.chunks?.count { it.status == ChunkStatus.QUEUED } ?: 0
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(view.turns.size) { if (view.turns.isNotEmpty()) list.animateScrollToItem(view.turns.size - 1) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel(session, color = Pawn.Cyan, modifier = Modifier.weight(1f))
            if (live) HudLabel("live", color = Pawn.Rec)
            Spacer(Modifier.width(8.dp))
            HudIconButton(HudIcons.Refresh, "Refresh", enabled = !view.loading) { scope.launch { app.transcripts.refresh(session) } }
        }
        HudLabel("${view.turns.size} turns · ${hudClock(view.duration)} transcribed" + (if (view.files > 0) " · ${view.files} files" else ""), modifier = Modifier.padding(vertical = 4.dp), style = HudType.micro)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(view.turns) { TurnLine(it) }
            item { TranscriptFooter(view, pendingChunks(queued, view)) }
        }
    }
}
