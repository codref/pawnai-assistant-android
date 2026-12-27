package com.pawnai.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.recorder.RecorderConfig
import com.pawnai.assistant.recorder.SessionNameGenerator
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.sdk.TakeOptions
import com.pawnai.assistant.skills.pawn.PawnServerClient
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewTakeSheet(app: AppContainer, onDismiss: () -> Unit, onStarted: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                app.recorder.start(label.ifEmpty { null }, TakeOptions(live = live, chunkSeconds = if (live) chunk else null))
                app.recorderSettings.updateLive { it.copy(byDefault = live, chunkSeconds = if (live) chunk else it.chunkSeconds) }
                state.hide()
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Pawn.Void,
        shape = HudShape,
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)) {
            HudCard(Pawn.Rec) {
                HudLabel("● new take", color = Pawn.Rec, size = 13.sp)
                Spacer(Modifier.height(10.dp))
                HudLabel("session name", size = 10.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HudField(name, { name = it }, "session name", Modifier.weight(1f)) { start() }
                    Spacer(Modifier.width(6.dp))
                    HudButton("↻") { name = SessionNameGenerator.generate() }
                }
                if (label.isNotEmpty() && label != name.trim()) HudLabel("saved as $label", size = 10.sp, modifier = Modifier.padding(top = 3.dp))
                if (exists) Text(
                    "“$label” already exists on the server: this take will be added to it.",
                    color = Pawn.Amber, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp),
                )

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        HudLabel("live transcript", color = if (live) Pawn.Think else Pawn.Muted, size = 11.sp)
                        Text(
                            when {
                                !s3 -> "S3 isn't set up (Settings › Recording): chunks stay on the phone."
                                config.publishMode == RecorderConfig.PER_CHUNK && !live -> "Settings already send every chunk."
                                live -> "Each chunk is transcribed as soon as it is cut: read along while talking."
                                else -> "One transcription when the take ends."
                            },
                            color = Pawn.Muted, fontSize = 11.sp,
                        )
                    }
                    HudToggle(live, { live = it }, on = Pawn.Think, enabled = s3)
                }
                if (live) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HudLabel("chunk", size = 10.sp)
                        (LIVE_CHUNKS + liveSettings.chunkSeconds).distinct().sorted().forEach { n ->
                            HudChip("${n}s", if (chunk == n) Pawn.Think else Pawn.CyanDim, filled = chunk == n) { chunk = n }
                        }
                    }
                    HudLabel("shorter = faster transcript, more jobs", size = 9.sp, modifier = Modifier.padding(top = 3.dp))
                }

                error?.let { Text(it, color = Pawn.Fault, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton("cancel", color = Pawn.Muted) { scope.launch { state.hide(); onDismiss() } }
                    Spacer(Modifier.weight(1f))
                    HudButton(if (busy) "starting…" else "● start", color = Pawn.Rec, enabled = !busy) { start() }
                }
            }
        }
    }
}
