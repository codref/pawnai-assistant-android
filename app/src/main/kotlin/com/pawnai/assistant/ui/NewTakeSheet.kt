package com.pawnai.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.recorder.RecorderConfig
import com.pawnai.assistant.recorder.SessionNameGenerator
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.sdk.TakeOptions
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudLine
import com.pawnai.assistant.ui.hud.HudSheet
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LIVE_CHUNKS = listOf(15, 30, 60)

/**
 * `● REC` from the Console: name the session (a generated name to start from), choose a live take (each
 * chunk transcribed as it is cut, so the transcript can be read during the conversation) and its chunk
 * length, start.
 */
@Composable
fun NewTakeSheet(app: AppContainer, onDismiss: () -> Unit, onStarted: () -> Unit) {
    val scope = rememberCoroutineScope()
    val liveSettings by app.recorderSettings.live.collectAsStateWithLifecycle()
    val config by app.recorderSettings.state.collectAsStateWithLifecycle()
    val s3 = config.hasS3()
    var name by remember { mutableStateOf(SessionNameGenerator.generate()) }
    var live by remember { mutableStateOf(liveSettings.byDefault && s3) }
    var chunk by remember { mutableStateOf(liveSettings.chunkSeconds) }
    var exists by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val label = SessionNameGenerator.normalize(name)
    // The call on now, or about to start: a take under its name is linked to it.
    val call = remember { app.alerts.current() }

    // Does pawn-server already know this name? A take under it would be added to that session.
    LaunchedEffect(label) {
        exists = false
        val server = app.brain.server
        if (label.isEmpty() || !server.configured) return@LaunchedEffect
        delay(400)
        exists = withContext(Dispatchers.IO) { runCatching { PawnServerClient(server.url, server.token, 5_000).sessionExists(label) }.getOrDefault(false) }
    }

    fun start() {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try {
                val mine = call?.takeIf { SessionNameGenerator.normalize(it.second.session) == label }
                app.insights.event(mine?.second?.eventId.orEmpty())
                val started = app.recorder.start(label.ifEmpty { null }, TakeOptions(live = live, chunkSeconds = if (live) chunk else null))
                mine?.let { (alert, brief) -> app.alerts.linked(brief.eventId, started.label, alert.key) }
                app.recorderSettings.updateLive { it.copy(byDefault = live, chunkSeconds = if (live) chunk else it.chunkSeconds) }
                onStarted()
            } catch (e: RecorderException) {
                error = when (e.reason) {
                    RecorderException.Reason.ALREADY_RECORDING -> "Already recording."
                    RecorderException.Reason.NO_MIC -> "The microphone is not available (${e.message})."
                    else -> e.message
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    HudSheet(onDismiss, "new take", Pawn.Rec) {
        Column {
            Column {
                HudLabel("session name", style = HudType.micro)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HudLine(name, { name = it }, "session name", Modifier.weight(1f)) { start() }
                    Spacer(Modifier.width(6.dp))
                    HudIconButton(HudIcons.Refresh, "Another name") { name = SessionNameGenerator.generate() }
                }
                if (call != null) HudButton(call.second.title, quiet = true, icon = HudIcons.Calendar) { name = call.second.session }
                if (label.isNotEmpty() && label != name.trim()) HudLabel("saved as $label", modifier = Modifier.padding(top = 3.dp), style = HudType.micro)
                if (exists) HudText("“$label” already exists on the server: this take will be added to it.", color = Pawn.Amber, modifier = Modifier.padding(top = 3.dp), style = HudType.small)

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        HudLabel("live transcript", color = if (live) Pawn.Think else Pawn.Muted)
                        HudText(when {
                                !s3 -> "S3 isn't set up (Settings › Recording): chunks stay on the phone."
                                config.publishMode == RecorderConfig.PER_CHUNK && !live -> "Settings already send every chunk."
                                live -> "Each chunk is transcribed as soon as it is cut: read along while talking."
                                else -> "One transcription when the take ends."
                            }, color = Pawn.Muted, style = HudType.small)
                    }
                    HudToggle(live, { live = it }, on = Pawn.Think, enabled = s3)
                }
                if (live) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HudLabel("chunk", style = HudType.micro)
                        (LIVE_CHUNKS + liveSettings.chunkSeconds).distinct().sorted().forEach { n ->
                            HudChoice("${n}s", chunk == n, color = Pawn.Think) { chunk = n }
                        }
                    }
                    HudLabel("shorter = faster transcript, more jobs", modifier = Modifier.padding(top = 3.dp), style = HudType.micro)
                }

                error?.let { HudText(it, color = Pawn.Fault, modifier = Modifier.padding(top = 8.dp), style = HudType.small) }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton("cancel", color = Pawn.Muted) { onDismiss() }
                    Spacer(Modifier.weight(1f))
                    HudButton(if (busy) "starting…" else "start", color = Pawn.Rec, enabled = !busy, filled = true, icon = HudIcons.Record) { start() }
                }
            }
        }
    }
}
