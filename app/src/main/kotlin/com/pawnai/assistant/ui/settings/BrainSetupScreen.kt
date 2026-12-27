package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.edge.EdgeAsrModels
import com.pawnai.assistant.edge.EdgeRole
import com.pawnai.assistant.llm.BackendId
import com.pawnai.assistant.llm.BrainConfig
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.ui.Pawn
import com.pawnai.assistant.ui.PawnMono
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SAMPLE = mapOf(
    Lang.IT to "Raccontami qualcosa sulla storia di Genova",
    Lang.EN to "Tell me something about the history of Genoa",
)

/**
 * Brain setup: who answers what no local skill matched, in order. Mirrors the Voice screen: the
 * first backend that is available and does not decline answers; local skills always run first.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrainSetupScreen(app: AppContainer) {
    val settings = app.brainSettings
    val config by settings.config.collectAsState()
    val scope = rememberCoroutineScope()
    var lang by remember { mutableStateOf(Lang.IT) }
    var text by remember { mutableStateOf(SAMPLE.getValue(Lang.IT)) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<BackendId?>(null) }
    var models by remember { mutableStateOf<List<String>?>(null) }
    var modelsError by remember { mutableStateOf<String?>(null) }
    val status = remember { mutableStateMapOf<BackendId, String?>() }
    // The server's ASR choices; null until fetched, or when the server is old/unreachable (→ ASR_CHOICES).
    var asrModels by remember { mutableStateOf<EdgeAsrModels?>(null) }
    LaunchedEffect(config.remoteAsr) {
        if (config.remoteAsr && asrModels == null) {
            asrModels = runCatching { withContext(Dispatchers.IO) { app.brain.edge.asrModels() } }
                .getOrNull()?.takeIf { it.models.isNotEmpty() }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            BackendId.entries.forEach { status[it] = app.brain.unavailable(it) }
            delay(1_000)
        }
    }
    var openPicker by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(expanded, openPicker) {
        val wantsModels = expanded == BackendId.PAWN || expanded == BackendId.REMOTE || openPicker == "phrase"
        if (wantsModels && models == null && app.brain.server.configured) {
            val s = app.brain.server
            runCatching { withContext(Dispatchers.IO) { PawnServerClient(s.url, s.token).models() } }
                .onSuccess { models = it; modelsError = null }
                .onFailure { modelsError = it.message }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Pawn.Void).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Local skills (clock, timer, phone, notes…) always answer first and never leave the phone. " +
                "Anything else goes to the first backend in this list that is available; when it can't answer " +
                "(server unreachable, model missing) the next one does. A failing server is skipped for a minute.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Lang.IT, Lang.EN).forEach { l ->
                FilterChip(selected = lang == l, onClick = { lang = l; text = SAMPLE.getValue(l) }, label = { Text(l.name) })
            }
        }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Test question") }, maxLines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    busy = true
                    scope.launch {
                        result = try { app.brain.probe(text, lang) } catch (e: Exception) { "failed: ${e.message}" } finally { busy = false }
                    }
                },
                enabled = !busy && text.isNotBlank(),
            ) { Text(if (busy) "Asking…" else "Ask as Pawn would") }
        }
        Text("A test is a real turn: it goes into your voice conversation, and a local command really runs.", color = Pawn.Muted, fontSize = 11.sp)
        if (result.isNotEmpty()) Text(result, color = Pawn.Text, fontFamily = PawnMono, fontSize = 12.sp)

        config.order.forEachIndexed { rank, id ->
            BackendCard(
                rank = rank + 1,
                id = id,
                config = config,
                status = status[id],
                expanded = expanded == id,
                serverModel = app.brain.pawn.serverModel,
                models = models,
                modelsError = modelsError,
                onExpand = { expanded = if (expanded == id) null else id },
                onMove = { settings.move(id, it) },
                onEnable = { settings.setEnabled(id, it) },
                onModel = { if (id == BackendId.REMOTE) settings.setIntentModel(it) else settings.setPawnModel(it) },
            )
        }

        SectionHeader("Server models")
        Text(
            "Speech recognition and reply wording can also use pawn-server's models. Each falls back to the phone " +
                "when the server is slow or unreachable.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        val asrStatus = app.brain.edge.gate.unavailable(EdgeRole.ASR)
        ToggleRow(
            "Server speech recognition",
            "The server transcribes each command and tells the languages apart; the phone's recognizer is the fallback. " +
                (if (config.remoteAsr) asrStatus?.let { "Now: $it." } ?: "Now: ready." else "Off: the phone's recognizer only."),
            config.remoteAsr,
        ) { settings.setRemoteAsr(it) }
        if (config.remoteAsr) {
            val choices = asrChoices(asrModels, config.asrModel)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { (v, label) ->
                    FilterChip(selected = config.asrModel == v, onClick = { settings.setAsrModel(v) }, label = { Text(label) })
                }
            }
            Text(
                asrDescription(asrModels, config.asrModel),
                color = Pawn.Muted, fontSize = 12.sp,
            )
        }
        ToggleRow(
            "Reword replies",
            "Local skills' replies (\"Timer di 5 minuti avviato\") are reworded by the server's model, keeping every " +
                "number and date; in French, German… they are also translated. Server answers are never reworded.",
            config.phrase,
        ) { settings.setPhrase(it) }
        if (config.phrase) {
            Row(Modifier.fillMaxWidth().clickable { openPicker = if (openPicker == "phrase") null else "phrase" }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(config.phraseModel.ifBlank { "Server default" }, color = Pawn.Cyan)
                    Text("model for wording", color = Pawn.Muted, fontSize = 12.sp)
                }
                Text(if (openPicker == "phrase") "▴" else "▾", color = Pawn.Cyan, fontSize = 18.sp)
            }
            if (openPicker == "phrase") ModelList(models, modelsError, config.phraseModel) { settings.setPhraseModel(it) }
        }
        Spacer(Modifier.size(24.dp))
    }
}

@Composable
private fun BackendCard(
    rank: Int,
    id: BackendId,
    config: BrainConfig,
    status: String?,
    expanded: Boolean,
    serverModel: String?,
    models: List<String>?,
    modelsError: String?,
    onExpand: () -> Unit,
    onMove: (Int) -> Unit,
    onEnable: (Boolean) -> Unit,
    onModel: (String) -> Unit,
) {
    val enabled = id in config.enabled
    Column(
        Modifier.fillMaxWidth()
            .border(1.dp, if (enabled) Pawn.CyanDim else Pawn.Muted.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
            .background(Pawn.Panel, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$rank", color = if (enabled) Pawn.Cyan else Pawn.Muted, fontSize = 22.sp, fontFamily = PawnMono, modifier = Modifier.width(28.dp))
            Column(Modifier.weight(1f)) {
                Text(id.title, color = Pawn.Text, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(8.dp).background(if (status == null) Pawn.Speak else Pawn.Amber, CircleShape))
                    Text(" " + (status ?: "ready"), color = Pawn.Muted, fontSize = 12.sp)
                }
            }
            TextButton(onClick = { onMove(-1) }, enabled = rank > 1, modifier = Modifier.size(40.dp), contentPadding = PaddingValues(0.dp)) { Text("▲") }
            TextButton(onClick = { onMove(1) }, enabled = rank < config.order.size, modifier = Modifier.size(40.dp), contentPadding = PaddingValues(0.dp)) { Text("▼") }
            Switch(checked = enabled, onCheckedChange = onEnable)
        }
        Text(id.blurb, color = Pawn.Muted, fontSize = 12.sp)
        if (id == BackendId.REMOTE) {
            Row(Modifier.fillMaxWidth().clickable(onClick = onExpand), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(config.intentModel.ifBlank { "Server default" }, color = Pawn.Cyan)
                    Text("model for commands", color = Pawn.Muted, fontSize = 12.sp)
                }
                Text(if (expanded) "▴" else "▾", color = Pawn.Cyan, fontSize = 18.sp)
            }
            if (expanded) ModelList(models, modelsError, config.intentModel, onModel)
        } else if (id == BackendId.PAWN) {
            val label = config.pawnModel.ifBlank { "Server voice model" + (serverModel?.let { " ($it)" } ?: "") }
            Row(Modifier.fillMaxWidth().clickable(onClick = onExpand), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, color = Pawn.Cyan)
                    Text("model for voice turns", color = Pawn.Muted, fontSize = 12.sp)
                }
                Text(if (expanded) "▴" else "▾", color = Pawn.Cyan, fontSize = 18.sp)
            }
            if (expanded) {
                ModelRow("Server voice model", serverModel ?: "set in the portal: Settings → Models", config.pawnModel.isBlank()) { onModel("") }
                when {
                    modelsError != null -> Text("Can't list models: $modelsError", color = Pawn.Amber, fontSize = 12.sp)
                    models == null -> Text("Loading models…", color = Pawn.Muted, fontSize = 12.sp)
                    else -> models.forEach { m -> ModelRow(m, null, config.pawnModel == m) { onModel(m) } }
                }
            }
        } else {
            Text("Its answers have no server memory; it keeps only this phone's skills as tools.", color = Pawn.Muted, fontSize = 11.sp)
        }
    }
}

/** "Server default" plus the server's catalog; [selected] empty = the default. */
@Composable
private fun ModelList(models: List<String>?, error: String?, selected: String, onModel: (String) -> Unit) {
    ModelRow("Server default", null, selected.isBlank()) { onModel("") }
    when {
        error != null -> Text("Can't list models: $error", color = Pawn.Amber, fontSize = 12.sp)
        models == null -> Text("Loading models…", color = Pawn.Muted, fontSize = 12.sp)
        else -> models.forEach { m -> ModelRow(m, null, selected == m) { onModel(m) } }
    }
}

@Composable
private fun ToggleRow(title: String, blurb: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Pawn.Text, fontWeight = FontWeight.SemiBold)
            Text(blurb, color = Pawn.Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ModelRow(title: String, hint: String?, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, color = Pawn.Text, fontSize = 14.sp, fontFamily = PawnMono)
            hint?.let { Text(it, color = Pawn.Muted, fontSize = 11.sp) }
        }
    }
}

/** Chips: the server's list when it sent one, else [ASR_CHOICES]; a saved choice the server lacks stays visible. */
private fun asrChoices(server: EdgeAsrModels?, selected: String): List<Pair<String, String>> {
    if (server == null) return ASR_CHOICES
    val default = server.default?.takeIf { it.isNotBlank() }?.let { "default ($it)" } ?: "default"
    val list = listOf("" to default) + server.models.map { m ->
        m.id to (if (m.serverEngine) m.label.substringAfterLast('/') else m.id)
    }
    return if (selected.isNotEmpty() && list.none { it.first == selected }) list + (selected to "$selected (not on server)") else list
}

private fun asrDescription(server: EdgeAsrModels?, selected: String): String {
    if (server == null) return when (selected) {
        "" -> "The server's choice (edge.asr_model)."
        "parakeet" -> "The server's main transcription engine, the one used for recordings (Parakeet TDT v3, or " +
            "Whisper large-v3 if the server is set to it). No language detection: mixed Italian and English stays " +
            "as spoken, and the language is guessed from the words."
        else -> "A $selected faster-whisper model kept for commands. Larger is more accurate and slower; " +
            "it detects the language among the enabled ones."
    }
    val id = selected.ifEmpty { server.default.orEmpty() }
    val m = server.models.firstOrNull { it.id == id }
        ?: return if (selected.isEmpty()) "The server's choice (edge.asr_model)."
        else "This server doesn't offer \"$selected\"; commands will fail over to the phone's recognizer."
    val prefix = if (selected.isEmpty()) "The server's choice (edge.asr_model): " else ""
    val body = if (m.serverEngine) "the server's main transcription engine, the one used for recordings (${m.label})."
    else "${m.label}, a small model kept for commands. Larger is more accurate and slower."
    val language = if (m.detectsLanguage) " It detects the language among the enabled ones."
    else " No language detection: mixed Italian and English stays as spoken, and the language is guessed from the words."
    return prefix + (if (prefix.isEmpty()) body.replaceFirstChar { it.uppercase() } else body) + language
}

/** What pawn-server's `/v1/pawn/edge/asr` accepts as `model` ("" = the server's `edge.asr_model`); the fallback list. */
private val ASR_CHOICES = listOf(
    "" to "default", "tiny" to "tiny", "base" to "base", "small" to "small", "medium" to "medium", "parakeet" to "parakeet",
)
