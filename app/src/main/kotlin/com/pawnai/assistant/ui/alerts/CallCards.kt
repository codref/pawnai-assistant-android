package com.pawnai.assistant.ui.alerts

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.alerts.AlertDesk
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.skills.calls.CallBrief
import com.pawnai.assistant.ui.MarkdownLite
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudCard
import com.pawnai.assistant.ui.hud.HudFold
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.NeonTitle
import com.pawnai.assistant.ui.hud.Pawn
import kotlinx.coroutines.launch

/** The briefing of a call about to start: countdown, people, topics, promises, notes, Join and Record. */
@Composable
fun CallCards(app: AppContainer) {
    val book by app.alerts.book.collectAsStateWithLifecycle()
    val cards by app.alerts.cards.collectAsStateWithLifecycle()
    val recorder by app.recorder.status.collectAsStateWithLifecycle()
    val open = book.calls.filter { it.open }
    if (open.isEmpty()) return
    val now = rememberNow()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(open.any { it.over <= now }) { if (open.any { it.over <= System.currentTimeMillis() }) app.alerts.prune() }
    open.forEach { a ->
        val brief = app.alerts.brief(a) ?: return@forEach
        CallCard(
            brief, a.start, now, cards[a.key] ?: AlertDesk.CardState(), recorder.recording,
            onJoin = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(brief.joinUrl)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "No app opens this link", Toast.LENGTH_LONG).show()
                }
            },
            onRecord = { scope.launch { app.alerts.record(a.key) } },
            onSnooze = { app.alerts.snooze(a.key, System.currentTimeMillis() + AlertDesk.CALL_SNOOZE_MS) },
            onPrep = { app.alerts.prepare(brief) },
            onClose = { app.alerts.close(a.key) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CallCard(
    brief: CallBrief, start: Long, now: Long, card: AlertDesk.CardState, recording: Boolean,
    onJoin: () -> Unit, onRecord: () -> Unit, onSnooze: () -> Unit, onPrep: () -> Unit, onClose: () -> Unit,
) {
    val soon = start - now < 2 * 60_000
    val accent = if (soon) Pawn.Amber else Pawn.Cyan
    var notes by rememberSaveable(brief.eventId, brief.startKey) { mutableStateOf(true) }
    HudCard(accent, Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudIcon(HudIcons.Calendar, null, tint = accent, size = 14.dp)
            Spacer(Modifier.width(6.dp))
            HudLabel("next call", color = accent)
            Spacer(Modifier.weight(1f))
            HudText(countdown(start, now), color = accent, style = HudType.lead)
            HudIconButton(HudIcons.Close, "Close the briefing", tint = Pawn.Muted, size = 16.dp, onClick = onClose)
        }
        NeonTitle(brief.title, maxLines = 2, color = accent)
        if (brief.attendees.isNotEmpty()) Fact(HudIcons.People, brief.people(Lang.EN, limit = 6))
        if (brief.topics.isNotEmpty()) Fact(HudIcons.Bookmark, brief.topics.joinToString(" · "))
        brief.commitments.forEach { Fact(HudIcons.Check, it, Pawn.Amber) }
        if (brief.prep.isNotBlank()) {
            HudFold("notes", notes, { notes = !notes }, color = Pawn.Think)
            if (notes) MarkdownLite(brief.prep, Modifier.padding(start = 20.dp))
        }
        if (card.session.isNotEmpty()) Fact(HudIcons.Record, "recording as ${card.session}", Pawn.Rec)
        if (card.error.isNotEmpty()) HudText(card.error, color = Pawn.Fault, style = HudType.small)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (brief.joinUrl.isNotEmpty()) HudButton("join", color = accent, filled = true, icon = HudIcons.Link, onClick = onJoin)
            if (card.session.isEmpty()) HudButton(if (recording) "this is the take" else "record", color = Pawn.Rec, icon = HudIcons.Record, onClick = onRecord)
            if (start > now) HudButton("5 min", color = Pawn.Muted, icon = HudIcons.Moon, onClick = onSnooze)
            if (brief.prep.isBlank() && brief.eventId.isNotEmpty())
                HudButton(if (card.writing) "writing notes…" else "write notes", color = Pawn.Think, enabled = !card.writing, icon = HudIcons.Insight, onClick = onPrep)
        }
    }
}

@Composable
private fun Fact(icon: ImageVector, text: String, color: Color = Pawn.Text) = Row(Modifier.padding(top = 4.dp)) {
    HudIcon(icon, null, Modifier.padding(top = 2.dp), tint = if (color == Pawn.Text) Pawn.Muted else color, size = 14.dp)
    Spacer(Modifier.width(6.dp))
    HudText(text, color = color, style = HudType.small)
}
