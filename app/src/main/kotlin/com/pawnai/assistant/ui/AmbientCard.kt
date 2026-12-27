package com.pawnai.assistant.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.recorder.ambient.AmbientMonitor
import com.pawnai.assistant.recorder.ambient.AmbientSnapshot
import com.pawnai.assistant.recorder.ambient.AmbientState
import com.pawnai.assistant.recorder.ambient.Candidate
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudCard
import com.pawnai.assistant.ui.hud.HudFold
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudLine
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudTinyShape
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.hudClock
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val VERDICT = mapOf(
    AmbientState.LISTENING to "not checked yet",
    AmbientState.CHECKING to "checking…",
    AmbientState.PROMOTED to "will be kept",
    AmbientState.UNDECIDED to "undecided — keep it?",
    AmbientState.REJECTED to "will be dropped",
    AmbientState.FAILED to "upload failed",
    AmbientState.DISCARDED to "discarded",
)

private fun verdictColor(state: String) = when (state) {
    AmbientState.PROMOTED -> Pawn.Speak
    AmbientState.CHECKING -> Pawn.Think
    AmbientState.UNDECIDED -> Pawn.Amber
    AmbientState.REJECTED, AmbientState.DISCARDED -> Pawn.Muted
    AmbientState.FAILED -> Pawn.Fault
    else -> Pawn.Cyan
}

private val CAN_KEEP = setOf(AmbientState.LISTENING, AmbientState.CHECKING, AmbientState.UNDECIDED, AmbientState.REJECTED)
private val REVIEW = setOf(AmbientState.UNDECIDED, AmbientState.REJECTED, AmbientState.FAILED)

private fun startedMs(c: Candidate) = runCatching { OffsetDateTime.parse(c.startedAt).toInstant().toEpochMilli() }.getOrNull()
private fun hhmm(iso: String?) = runCatching { OffsetDateTime.parse(iso).format(DateTimeFormatter.ofPattern("EEE HH:mm")) }.getOrDefault("")
private fun mins(s: Double) = if (s >= 60) "${Math.round(s / 60)} min" else "${Math.round(s)} s"

/**
 * AMBIENT on the Console (a port of the Linux HUD's AmbientPanel): what the always-on listener is doing,
 * its health, the conversation being captured (title, verdict, reason, name) and the controls to steer
 * it — Keep, Cut & send, Discard — plus the conversations waiting for review. The header alone shows
 * when collapsed; the switch turns ambient on and off.
 */
@Composable
fun AmbientCard(app: AppContainer, modifier: Modifier = Modifier) {
    val amb = app.ambient
    val on by amb.on.collectAsStateWithLifecycle()
    val hostError by amb.error.collectAsStateWithLifecycle()
    val snap by amb.monitor.snapshot.collectAsStateWithLifecycle()
    val review = snap.candidates.filter { it.state in REVIEW && it.closed }
    if (!on && review.isEmpty() && hostError == null) return

    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("console", Context.MODE_PRIVATE) }
    var expanded by remember { mutableStateOf(prefs.getBoolean("ambient_expanded", true)) }
    var wave by remember { mutableStateOf(prefs.getBoolean("ambient_wave", false)) }
    var reviewOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val cur = snap.current
    val live = cur != null && cur.state != AmbientState.DISCARDED
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live) { while (live) { now = System.currentTimeMillis(); delay(1000) } }

    val (head, tone) = when {
        hostError != null -> "error" to Pawn.Fault
        !on -> "off" to Pawn.Muted
        snap.paused != null -> "paused · ${pauseText(snap.paused)}" to Pawn.Amber
        live -> "rec " + hudClock(((now - (startedMs(cur) ?: now)) / 1000.0)) to Pawn.Rec
        else -> "listening" to Pawn.Cyan
    }

    fun act(f: () -> Unit) {
        error = null
        try { f() } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
    }

    HudCard(if (live) Pawn.Rec else if (on) Pawn.Cyan else Pawn.CyanDim, modifier.padding(top = 8.dp)) {
        // -- header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable { expanded = !expanded; prefs.edit().putBoolean("ambient_expanded", expanded).apply() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudIcon(if (expanded) HudIcons.Down else HudIcons.Chevron, null, tint = Pawn.Muted, size = 14.dp)
                Spacer(Modifier.width(6.dp))
                HudLabel("ambient")
                Spacer(Modifier.width(8.dp))
                HudLabel(head, color = tone)
                if (!expanded && cur != null && cur.title.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    HudText(cur.title, maxLines = 1, style = HudType.small)
                }
            }
            if (on) HudIconButton(HudIcons.Wave, "Waveform", tint = if (wave) Pawn.Cyan else Pawn.Muted) { wave = !wave; prefs.edit().putBoolean("ambient_wave", wave).apply() }
            HudToggle(on, { v -> scope.launch { runCatching { amb.setEnabled(v) }.onFailure { error = it.message } } }, on = Pawn.Cyan)
        }
        if (!expanded) return@HudCard

        hostError?.let { HudText(it, color = Pawn.Fault, style = HudType.small) }
        if (on) HealthLine(app, snap)
        if (on && wave) {
            Spacer(Modifier.height(4.dp))
            Waveform(amb.meter, if (live) Pawn.Rec else Pawn.Cyan, seconds = 5, height = 32.dp)
        }
        if (on) GainKnob(amb.gain, if (live) Pawn.Rec else Pawn.Cyan)

        // -- the conversation being captured
        if (cur != null) {
            Spacer(Modifier.height(6.dp))
            HudText(cur.title.ifBlank { "Conversation" })
            Row(verticalAlignment = Alignment.CenterVertically) {
                HudLabel("since ${hhmm(cur.startedAt)} · ${mins(cur.speechS)} speech · ", style = HudType.micro)
                HudLabel(VERDICT[cur.state] ?: cur.state, color = verdictColor(cur.state), style = HudType.micro)
            }
            if (cur.reason.isNotBlank()) HudText(cur.reason, color = Pawn.Muted, style = HudType.small)
            if (cur.state != AmbientState.DISCARDED) CandidateControls(app, cur, live = true, onError = { error = it })
        } else if (on && snap.paused == null) {
            Spacer(Modifier.height(4.dp))
            HudLabel("waiting for a conversation…", style = HudType.micro)
        }

        error?.let { HudText(it, color = Pawn.Fault, modifier = Modifier.padding(top = 4.dp), style = HudType.small) }

        // -- to review
        if (review.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            HudFold("${review.size} conversation${if (review.size > 1) "s" else ""} to review", reviewOpen, { reviewOpen = !reviewOpen }, color = Pawn.Amber)
            if (reviewOpen) review.take(8).forEach { c ->
                Column(Modifier.padding(top = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).background(verdictColor(c.state), HudTinyShape))
                        Spacer(Modifier.width(6.dp))
                        HudText((c.title.ifBlank { c.label ?: "Conversation" }) + " · ${hhmm(c.startedAt)} · ${mins(c.durationS)}", maxLines = 1, modifier = Modifier.weight(1f), style = HudType.small)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = 12.dp, top = 3.dp)) {
                        HudButton("keep", color = Pawn.Speak) { act { amb.monitor.promote(c.id) } }
                        ConfirmDiscard { act { amb.monitor.discard(c.id) } }
                    }
                }
            }
        }
    }
}

private fun pauseText(p: String?) = when (p) {
    AmbientMonitor.MANUAL -> "manual take"
    AmbientMonitor.ASSISTANT -> "assistant talking"
    else -> p.orEmpty()
}

/** Can it judge conversations, and where do kept ones go? */
@Composable
private fun HealthLine(app: AppContainer, snap: AmbientSnapshot) {
    val amb = app.ambient
    val blocker = amb.checkBlocker()
    val parts = buildList<Pair<String, Color>> {
        add(
            when {
                !snap.checker -> "no checker" to Pawn.Amber
                blocker != null -> "checker down" to Pawn.Amber
                else -> "checker ${amb.checkModelName ?: "ready"}" to Pawn.Speak
            },
        )
        add(if (amb.canUpload) "uploads to S3" to Pawn.Speak else "phone only (no S3)" to Pawn.Amber)
        add("keeps ${amb.settings.retentionDays.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }}d" to Pawn.Muted)
    }
    Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        parts.forEach { (t, c) -> HudLabel(t, color = c, style = HudType.micro) }
    }
    blocker?.let { HudText(it, color = Pawn.Muted, style = HudType.micro) }
}

/** Name field, Keep, Cut & send, Discard (two taps) for the open conversation. */
@Composable
private fun CandidateControls(app: AppContainer, cur: Candidate, live: Boolean, onError: (String) -> Unit) {
    val monitor = app.ambient.monitor
    var name by remember(cur.id) { mutableStateOf(cur.label.orEmpty()) }
    var editing by remember(cur.id) { mutableStateOf(false) }
    LaunchedEffect(cur.label) { if (!editing) name = cur.label.orEmpty() }
    fun act(f: () -> Unit) = try { f() } catch (e: Exception) { onError(e.message ?: e.javaClass.simpleName) }
    val typed = name.trim().ifEmpty { null }

    Spacer(Modifier.height(6.dp))
    HudLine(name, { name = it; editing = true }, "name (optional)") {
        editing = false
        val l = name.trim()
        if (l.isNotEmpty() && l != cur.label) act { monitor.rename(cur.id, l) }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (cur.state in CAN_KEEP) HudButton("keep", color = Pawn.Speak) { editing = false; act { monitor.promote(cur.id, typed) } }
        if (live) HudButton("cut & send", color = Pawn.Rec, icon = HudIcons.Send) { editing = false; act { monitor.cut(typed) } }
        Spacer(Modifier.weight(1f))
        ConfirmDiscard { act { monitor.discard(cur.id) } }
    }
}

@Composable
private fun ConfirmDiscard(onDiscard: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }
    Box(Modifier.alpha(1f)) {
        HudButton(if (confirm) "delete audio?" else "discard", danger = true) {
            if (confirm) { confirm = false; onDiscard() } else confirm = true
        }
    }
}
