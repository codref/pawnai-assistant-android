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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.recorder.ambient.AmbientMonitor
import com.pawnai.assistant.recorder.ambient.AmbientState
import com.pawnai.assistant.recorder.ambient.Candidate
import com.pawnai.assistant.ui.Pawn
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
        Text(
            "Listens all the time and keeps only real conversations: 8 s of speech opens one, 2 minutes of silence " +
                "closes it. After 90 s of speech pawn-server transcribes it and decides; kept ones are uploaded as " +
                "ambient sessions when they close. Paused while you talk to Pawn or record by hand. " +
                "\"Attiva l'ascolto ambientale\", \"scarta questa conversazione\", \"chiudi e invia questa conversazione\".",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ambient listening", color = Pawn.Text, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { v -> scope.launch { runCatching { host.setEnabled(v) } } })
        }
        error?.let { Text(it, color = Pawn.Amber, fontSize = 13.sp) }
        if (!rec.hasS3()) Text("S3 is not set up (Recording page): kept conversations stay on the phone and show as failed.", color = Pawn.Amber, fontSize = 13.sp)
        OutlinedTextField(
            value = model, onValueChange = { model = it; host.setCheckModel(it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text("Check model (empty = the server's background model)") },
        )
        if (snap.paused != null) Text(if (snap.paused == AmbientMonitor.MANUAL) "Paused: recording by hand" else "Paused: talking to Pawn", color = Pawn.Muted, fontSize = 13.sp)

        SectionHeader("Conversations")
        if (snap.candidates.isEmpty()) Text("None yet.", color = Pawn.Muted, fontSize = 13.sp)
        for (c in snap.candidates) {
            Column(Modifier.fillMaxWidth()) {
                Text(c.label ?: c.title.ifEmpty { c.id }, color = Pawn.Text)
                Text(
                    listOfNotNull(
                        c.state + if (c.id == snap.current?.id) " · open" else "",
                        c.startedAt.take(16).replace('T', ' '),
                        "%d:%02d".format(c.durationS.toInt() / 60, c.durationS.toInt() % 60) + " · %.0f s speech".format(c.speechS),
                        c.reason.ifEmpty { null },
                        c.error,
                    ).joinToString(" · "),
                    color = if (c.state == AmbientState.FAILED) Pawn.Amber else Pawn.Muted, fontSize = 12.sp,
                )
                Row {
                    if (c.state != AmbientState.PUBLISHED) {
                        if (c.state != AmbientState.PROMOTED && !(c.state == AmbientState.DISCARDED && c.chunks.isEmpty()))
                            TextButton(onClick = { act { host.monitor.promote(c.id) } }) { Text(if (c.state == AmbientState.FAILED) "Retry" else "Keep") }
                        if (c.state != AmbientState.DISCARDED) {
                            TextButton(onClick = { renaming = c }) { Text("Rename") }
                            TextButton(onClick = { act { host.monitor.discard(c.id) } }) { Text("Discard") }
                        }
                    }
                    if (c.id == snap.current?.id)
                        TextButton(onClick = { act { host.monitor.cut() } }) { Text(if (c.state == AmbientState.DISCARDED) "Close" else "Cut & send") }
                }
            }
        }
    }

    renaming?.let { c ->
        var label by remember(c.id) { mutableStateOf(c.label ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = label, onValueChange = { label = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { act { host.monitor.rename(c.id, label) }; renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}
