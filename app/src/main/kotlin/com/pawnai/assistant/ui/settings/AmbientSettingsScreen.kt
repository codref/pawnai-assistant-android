package com.pawnai.assistant.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.recorder.ambient.AmbientMonitor
import com.pawnai.assistant.recorder.ambient.AmbientState
import com.pawnai.assistant.recorder.ambient.Candidate
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudDialog
import com.pawnai.assistant.ui.hud.HudField
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
import kotlinx.coroutines.launch

/** Ambient recording: the switch, the check model and the candidates (promote, discard, rename). */
@Composable
fun AmbientSettingsScreen(app: AppContainer) {
    val host = app.ambient
    val on by host.on.collectAsState()
    val error by host.error.collectAsState()
    val snap by host.monitor.snapshot.collectAsState()
    val rec by app.recorderSettings.state.collectAsState()
    var model by remember { mutableStateOf(host.settings.checkModel) }
    var renaming by remember { mutableStateOf<Candidate?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun act(f: () -> Unit) = try { f() } catch (e: Exception) { Toast.makeText(context, e.message ?: e.toString(), Toast.LENGTH_SHORT).show() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HudText("Listens all the time and keeps only real conversations: 8 s of speech opens one, 2 minutes of silence " +
                "closes it. After 90 s of speech pawn-server transcribes it and decides; kept ones are uploaded as " +
                "ambient sessions when they close. Paused while you talk to Pawn or record by hand. " +
                "\"Attiva l'ascolto ambientale\", \"scarta questa conversazione\", \"chiudi e invia questa conversazione\".", color = Pawn.Muted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudText("Ambient listening", modifier = Modifier.weight(1f))
            HudToggle(checked = on, onChange = { v -> scope.launch { runCatching { host.setEnabled(v) } } })
        }
        error?.let { HudText(it, color = Pawn.Amber) }
        if (!rec.hasS3()) HudText("S3 is not set up (Recording page): kept conversations stay on the phone and show as failed.", color = Pawn.Amber)
        HudField(value = model, onValueChange = { model = it; host.setCheckModel(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = "Check model (empty = the server's background model)")
        if (snap.paused != null) HudText(if (snap.paused == AmbientMonitor.MANUAL) "Paused: recording by hand" else "Paused: talking to Pawn", color = Pawn.Muted)

        SectionHeader("Conversations")
        if (snap.candidates.isEmpty()) HudText("None yet.", color = Pawn.Muted)
        for (c in snap.candidates) {
            Column(Modifier.fillMaxWidth()) {
                HudText(c.label ?: c.title.ifEmpty { c.id })
                HudText(listOfNotNull(
                        c.state + if (c.id == snap.current?.id) " · open" else "",
                        c.startedAt.take(16).replace('T', ' '),
                        "%d:%02d".format(c.durationS.toInt() / 60, c.durationS.toInt() % 60) + " · %.0f s speech".format(c.speechS),
                        c.reason.ifEmpty { null },
                        c.error,
                    ).joinToString(" · "), color = if (c.state == AmbientState.FAILED) Pawn.Amber else Pawn.Muted, style = HudType.small)
                Row {
                    if (c.state != AmbientState.PUBLISHED) {
                        if (c.state != AmbientState.PROMOTED && !(c.state == AmbientState.DISCARDED && c.chunks.isEmpty()))
                            HudButton(if (c.state == AmbientState.FAILED) "Retry" else "Keep", quiet = true) { act { host.monitor.promote(c.id) } }
                        if (c.state != AmbientState.DISCARDED) {
                            HudButton("Rename", quiet = true) { renaming = c }
                            HudButton("Discard", quiet = true) { act { host.monitor.discard(c.id) } }
                        }
                    }
                    if (c.id == snap.current?.id)
                        HudButton(if (c.state == AmbientState.DISCARDED) "Close" else "Cut & send", quiet = true) { act { host.monitor.cut() } }
                }
            }
        }
    }

    renaming?.let { c ->
        var label by remember(c.id) { mutableStateOf(c.label ?: "") }
        HudDialog("Rename", onDismiss = { renaming = null }, confirm = "Save", onConfirm = { act { host.monitor.rename(c.id, label) }; renaming = null }) {
            HudField(label, { label = it }, singleLine = true)
        }
    }
}
