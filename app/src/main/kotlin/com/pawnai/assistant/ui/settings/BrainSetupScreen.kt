package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.llm.BackendId
import com.pawnai.assistant.llm.BrainConfig
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.ui.Pawn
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
@Composable
fun BrainSetupScreen(app: PawnApp) {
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

    LaunchedEffect(Unit) {
        while (true) {
            BackendId.entries.forEach { status[it] = app.brain.unavailable(it) }
            delay(1_000)
        }
    }
    LaunchedEffect(expanded) {
        if (expanded == BackendId.PAWN && models == null && app.brain.server.configured) {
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
        if (result.isNotEmpty()) Text(result, color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)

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
                onModel = { settings.setPawnModel(it) },
            )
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
            Text("$rank", color = if (enabled) Pawn.Cyan else Pawn.Muted, fontSize = 22.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(28.dp))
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
        if (id == BackendId.PAWN) {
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

@Composable
private fun ModelRow(title: String, hint: String?, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, color = Pawn.Text, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            hint?.let { Text(it, color = Pawn.Muted, fontSize = 11.sp) }
        }
    }
}
