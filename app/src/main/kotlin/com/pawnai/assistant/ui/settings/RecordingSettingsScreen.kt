package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.recorder.GainSetting
import com.pawnai.assistant.recorder.RecorderConfig
import com.pawnai.assistant.recorder.S3ChunkUploader
import com.pawnai.assistant.ui.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where recordings go: the S3 bucket (pawnai-recorder's) and the PawnQueue topic that starts transcription. */
@Composable
fun RecordingSettingsScreen(app: AppContainer) {
    val settings = app.recorderSettings
    val c by settings.state.collectAsState()
    var access by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var check by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    @Composable
    fun field(label: String, value: String, number: Boolean = false, decimal: Boolean = false, set: (String) -> Unit) = OutlinedTextField(
        value = value, onValueChange = set, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = when {
            decimal -> KeyboardOptions(keyboardType = KeyboardType.Decimal)
            number -> KeyboardOptions(keyboardType = KeyboardType.Number)
            else -> KeyboardOptions.Default
        },
    )

    /** A 0–1 threshold: typed freely, saved once it parses; empty = the server's default. */
    @Composable
    fun threshold(label: String, value: Double?, set: (Double?) -> Unit) {
        var text by remember { mutableStateOf(value?.toString().orEmpty()) }
        field(label, text, decimal = true) { v ->
            text = v
            if (v.isBlank()) set(null) else v.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..1.0 }?.let(set)
        }
    }

    @Composable
    fun toggle(label: String, on: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Pawn.Text, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = set)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "\"Inizia a registrare come standup\", \"aggiungi una nota: …\", \"salva la registrazione\", \"ferma la registrazione\". " +
                "Chunks are ${c.format.uppercase()} files on the phone; with S3 set up they are uploaded and a transcribe-diarize " +
                "job goes to the queue, as pawnai-recorder does.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        SectionHeader("Input gain")
        val gain by settings.gain.collectAsState()
        Text(
            "The phone's own microphone records quietly for anyone not right next to it. Automatic gain follows the " +
                "voice up to the ceiling below; fixed gain always applies it. Takes and ambient listening start from this; " +
                "the gain knob on their Console cards changes it while they run.",
            color = Pawn.Muted, fontSize = 12.sp,
        )
        toggle("Automatic gain", gain.auto) { v -> settings.updateGain { it.copy(auto = v) } }
        Text(
            if (gain.auto) "Up to +${gain.db.toInt()} dB" else "+${gain.db.toInt()} dB",
            color = Pawn.Text, fontSize = 13.sp,
        )
        Slider(
            value = gain.db, valueRange = 0f..GainSetting.MAX_DB,
            onValueChange = { v -> settings.updateGain { it.copy(db = Math.round(v).toFloat()) } },
        )

        SectionHeader("S3")
        field("Endpoint (host:port or URL)", c.endpoint) { v -> settings.update { it.copy(endpoint = v) } }
        field("Bucket", c.bucket) { v -> settings.update { it.copy(bucket = v) } }
        field("Prefix", c.prefix) { v -> settings.update { it.copy(prefix = v) } }
        field("Region", c.region) { v -> settings.update { it.copy(region = v) } }
        toggle("Path-style URLs (MinIO)", c.pathStyle) { v -> settings.update { it.copy(pathStyle = v) } }
        toggle("Verify TLS certificates", c.verifySsl) { v -> settings.update { it.copy(verifySsl = v) } }
        OutlinedTextField(
            value = access, onValueChange = { access = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(if (c.accessKey.isNotEmpty()) "Access key (saved; type to replace)" else "Access key") },
        )
        OutlinedTextField(
            value = secret, onValueChange = { secret = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            label = { Text(if (c.secretKey.isNotEmpty()) "Secret key (saved; type to replace)" else "Secret key") },
        )
        Row {
            TextButton(enabled = access.isNotBlank() && secret.isNotBlank(), onClick = {
                settings.setKeys(access, secret); access = ""; secret = ""
            }) { Text("Save keys", color = Pawn.Cyan) }
            TextButton(enabled = c.endpoint.isNotBlank() && c.bucket.isNotBlank() && settings.hasKeys, onClick = {
                check = "checking…"
                scope.launch {
                    check = withContext(Dispatchers.IO) {
                        runCatching { S3ChunkUploader(settings.config()).use { it.check() }.getOrThrow() }
                            .fold({ "bucket reachable ✓" }, { "✗ ${it.message}" })
                    }
                }
            }) { Text("Check bucket", color = Pawn.Cyan) }
        }
        if (check.isNotEmpty()) Text(check, color = if (check.startsWith("✗")) Pawn.Fault else Pawn.Text, fontSize = 12.sp)

        SectionHeader("Queue")
        toggle("Publish transcription jobs", c.queueEnabled) { v -> settings.update { it.copy(queueEnabled = v) } }
        field("Topic", c.topic) { v -> settings.update { it.copy(topic = v) } }
        field("Producer name", c.producer) { v -> settings.update { it.copy(producer = v) } }
        Text("Transcription jobs", color = Pawn.Muted, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = c.publishMode == RecorderConfig.END_OF_SESSION, onClick = { settings.update { it.copy(publishMode = RecorderConfig.END_OF_SESSION) } }, label = { Text("one at the end") })
            FilterChip(selected = c.publishMode == RecorderConfig.PER_CHUNK, onClick = { settings.update { it.copy(publishMode = RecorderConfig.PER_CHUNK) } }, label = { Text("one per chunk") })
        }
        Text(
            "The take's analysis runs on the server when the last job is transcribed (session_completed). " +
                "Leave these empty to use the server's settings.",
            color = Pawn.Muted, fontSize = 12.sp,
        )
        threshold("Speaker-change threshold (0–1, empty: server)", c.threshold) { v -> settings.update { it.copy(threshold = v) } }
        threshold("Cross-chunk speaker threshold (0–1, empty: server)", c.crossFileThreshold) { v -> settings.update { it.copy(crossFileThreshold = v) } }
        Text("Transcription device", color = Pawn.Muted, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in listOf(null, "cpu", "cuda", "mps")) {
                FilterChip(selected = c.device == d, onClick = { settings.update { it.copy(device = d) } }, label = { Text(d ?: "server") })
            }
        }

        SectionHeader("Chunks")
        var chunk by remember { mutableStateOf(c.chunkSeconds.toString()) }
        field("Chunk length (seconds, 10–1800)", chunk, number = true) { v ->
            chunk = v
            v.toIntOrNull()?.takeIf { it in 10..1800 }?.let { n -> settings.update { it.copy(chunkSeconds = n) } }
        }

        SectionHeader("Live takes")
        Text(
            "A live take sends every chunk for transcription as soon as it is cut, so the transcript can be read on the " +
                "Console while the conversation goes on. Chosen per take in the ● REC sheet.",
            color = Pawn.Muted, fontSize = 12.sp,
        )
        val live by settings.live.collectAsState()
        toggle("Live by default", live.byDefault) { v -> settings.updateLive { it.copy(byDefault = v) } }
        var liveChunk by remember { mutableStateOf(live.chunkSeconds.toString()) }
        field("Live chunk length (seconds, 10–300)", liveChunk, number = true) { v ->
            liveChunk = v
            v.toIntOrNull()?.takeIf { it in 10..300 }?.let { n -> settings.updateLive { it.copy(chunkSeconds = n) } }
        }
    }
}
