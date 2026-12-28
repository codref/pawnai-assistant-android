package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.recorder.InsightCard
import com.pawnai.assistant.recorder.InsightsView.State
import com.pawnai.assistant.ui.hud.HudFold
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudSmallShape
import com.pawnai.assistant.ui.hud.HudTag
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.hudClock
import com.pawnai.assistant.ui.hud.neonSweep
import kotlinx.coroutines.launch

/** On the recording card: what the talk is about, and the cards pawn-server drew from it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsightsPanel(app: AppContainer, recording: Boolean) {
    val v by app.insights.view.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(true) }
    if (v.state == State.IDLE || v.state == State.UNSUPPORTED || (v.state == State.RECAP && v.blank)) return
    Column(Modifier.padding(top = 6.dp)) {
        HudFold("insights" + if (v.cards.isEmpty()) "" else " · ${v.cards.size}", open, { open = !open }, color = Pawn.Think) {
            val paused = v.state == State.PAUSED
            if (recording) HudIconButton(if (paused) HudIcons.Play else HudIcons.Pause, if (paused) "Resume insights" else "Pause insights", tint = Pawn.Muted, size = 16.dp) { app.insights.pause(!paused) }
        }
        if (!open) return@Column
        val note = when (v.state) {
            State.STARTING -> "connecting…"
            State.LISTENING -> if (v.blank) "listening: the first cards take a minute or two" else ""
            State.OFFLINE -> v.error.ifEmpty { "offline" } + " · recording goes on"
            State.PAUSED -> "paused"
            State.FINISHING -> "reading the last minutes…"
            else -> ""
        }
        if (note.isNotEmpty()) HudText(note, color = if (v.state == State.OFFLINE) Pawn.Amber else Pawn.Muted, style = HudType.small)
        if (v.topics.isNotEmpty()) FlowRow(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(4.dp)) {
            v.topics.forEachIndexed { i, t -> HudTag(t, if (i == 0) Pawn.Think else Pawn.Muted) }
        }
        if (v.state == State.RECAP && v.summary.isNotBlank()) HudText(v.summary, style = HudType.small)
        v.cards.asReversed().forEach { c ->
            Insight(c, canPin = recording, onPin = { scope.launch { runCatching { app.insights.pin(c) } } }) { app.insights.dismiss(c.id) }
        }
    }
}

@Composable
private fun Insight(c: InsightCard, canPin: Boolean, onPin: () -> Unit, onDismiss: () -> Unit) {
    val (label, color) = when (c.kind) {
        "question" -> "ask" to Pawn.Cyan
        "commitment" -> "commitment" to Pawn.Amber
        else -> "agreed" to Pawn.Speak
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp).background(Pawn.Well, HudSmallShape).neonSweep(c.id, color)
            .border(1.dp, color.copy(alpha = if (c.pinned) 0.9f else 0.35f), HudSmallShape).padding(start = 10.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudTag(label, color)
            Spacer(Modifier.width(8.dp))
            HudLabel(hudClock(c.atSec.toDouble()), style = HudType.micro)
            Spacer(Modifier.weight(1f))
            if (c.pinned) HudLabel("in the notes", Modifier.padding(end = 6.dp), color, HudType.micro)
            else if (canPin) HudIconButton(HudIcons.Pin, "Keep as a note", tint = color, size = 16.dp, onClick = onPin)
            HudIconButton(HudIcons.Close, "Dismiss", tint = Pawn.Muted, size = 14.dp, onClick = onDismiss)
        }
        HudText(c.text, Modifier.padding(end = 10.dp))
        if (c.why.isNotBlank()) HudText(c.why, Modifier.padding(end = 10.dp), Pawn.Muted, HudType.small)
        if (c.quote.isNotBlank()) HudText("“${c.quote}”", Modifier.padding(end = 10.dp, top = 2.dp), Pawn.Muted, HudType.micro)
    }
}
