package com.pawnai.assistant.voice

import android.media.AudioAttributes
import android.speech.tts.Voice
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.pawnai.assistant.audio.SpeakerRoute
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.ui.Pawn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val SAMPLE = mapOf(
    Lang.IT to "Ciao, sono Pawn. Ho fatto partire un timer di sette minuti. Nel frattempo, vuoi che ti racconti qualcosa sulla storia di Genova?",
    Lang.EN to "Hi, I'm Pawn. I've started a seven minute timer. Meanwhile, shall I tell you something about the history of Genoa?",
)

private enum class TestPath(val label: String, val attrs: AudioAttributes) {
    CALL("Speaker mode · call path", SpeakerRoute.attributes),
    MEDIA("Headphones · assistant path", AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()),
}

/**
 * Voice setup: pick and tune a voice for each engine, listen to it, and order the engines.
 * Pawn speaks with the first engine in the list that can; the others are fallbacks.
 */
@Composable
fun VoiceSetupScreen(app: PawnApp) {
    val settings = app.voiceSettings
    val config by settings.config.collectAsState()
    val scope = rememberCoroutineScope()
    var lang by remember { mutableStateOf(Lang.IT) }
    var text by remember { mutableStateOf(SAMPLE.getValue(Lang.IT)) }
    var path by remember { mutableStateOf(TestPath.CALL) }
    var googleVoices by remember { mutableStateOf<Set<Voice>>(emptySet()) }
    var expanded by remember { mutableStateOf<EngineId?>(null) }
    var busy by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<EngineId, String>() }
    var chainResult by remember { mutableStateOf("") }
    val status = remember { mutableStateMapOf<EngineId, String?>() }

    // Speaker mode plays on the call path: test there by default, with the speaker route entered.
    val output = remember(path) { VoiceOutput(app.voices, settings, path.attrs) }
    DisposableEffect(output) { onDispose { output.shutdown() } }

    LaunchedEffect(Unit) { googleVoices = runCatching { app.voices.google.voices() }.getOrDefault(emptySet()) }
    LaunchedEffect(lang) {
        while (true) {
            EngineId.entries.forEach { status[it] = app.voices.get(it).unavailable(lang) }
            delay(1_000)
        }
    }

    fun play(only: EngineId?) {
        if (busy) return
        busy = true
        scope.launch {
            val route = SpeakerRoute(app)
            if (path == TestPath.CALL) route.enter()
            try {
                val line = output.test(text, lang, only)
                if (only == null) chainResult = line else results[only] = line
            } finally {
                if (path == TestPath.CALL) route.exit()
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Pawn.Void).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("VOICE", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, letterSpacing = 4.sp)
        Text(
            "Pawn speaks with the first voice in this list that can. When it can't (server unreachable, " +
                "model missing, a language it doesn't speak), the next one takes over for that sentence.",
            color = Pawn.Muted, fontSize = 13.sp,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Lang.entries.forEach { l ->
                FilterChip(selected = lang == l, onClick = { lang = l; text = SAMPLE.getValue(l) }, label = { Text(l.name) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TestPath.entries.forEach { p -> FilterChip(selected = path == p, onClick = { path = p }, label = { Text(p.label, fontSize = 12.sp) }) }
        }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Test sentence") }, maxLines = 4)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { play(null) }, enabled = !busy) { Text("Speak as Pawn would") }
            TextButton(onClick = { output.stop() }) { Text("Stop") }
        }
        if (chainResult.isNotEmpty()) Text(chainResult, color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)

        config.order.forEachIndexed { rank, id ->
            EngineCard(
                rank = rank + 1,
                id = id,
                config = config,
                lang = lang,
                googleVoices = googleVoices,
                status = status[id],
                result = results[id],
                expanded = expanded == id,
                busy = busy,
                onExpand = { expanded = if (expanded == id) null else id },
                onMove = { settings.move(id, it) },
                onEnable = { settings.setEnabled(id, it) },
                onVoice = { f -> settings.setVoice(id, f) },
                onPlay = { play(id) },
            )
        }
        Spacer(Modifier.size(24.dp))
    }
}

@Composable
private fun EngineCard(
    rank: Int,
    id: EngineId,
    config: VoiceConfig,
    lang: Lang,
    googleVoices: Set<Voice>,
    status: String?,
    result: String?,
    expanded: Boolean,
    busy: Boolean,
    onExpand: () -> Unit,
    onMove: (Int) -> Unit,
    onEnable: (Boolean) -> Unit,
    onVoice: ((EngineVoice) -> EngineVoice) -> Unit,
    onPlay: () -> Unit,
) {
    val enabled = id in config.enabled
    val v = config.of(id)
    val voices = when (id) {
        EngineId.GOOGLE -> VoiceCatalog.google(googleVoices, if (lang == Lang.IT) "it" else "en")
        else -> VoiceCatalog.kokoroVoices
    }
    val selectedId = if (id == EngineId.GOOGLE && lang == Lang.EN) v.voiceEn else v.voice
    val selected = voices.firstOrNull { it.id == selectedId } ?: voices.firstOrNull()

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
        Row(Modifier.fillMaxWidth().clickable(onClick = onExpand), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(selected?.name ?: "default", color = Pawn.Cyan)
                Text(
                    listOfNotNull(selected?.traits, "speed %.2f".format(v.speed), if (id == EngineId.GOOGLE) "pitch %.2f".format(v.pitch) else null)
                        .joinToString(" · "),
                    color = Pawn.Muted, fontSize = 12.sp,
                )
            }
            Text(if (expanded) "▴" else "▾", color = Pawn.Cyan, fontSize = 18.sp)
        }
        if (expanded) {
            if (id == EngineId.GOOGLE) Text("Voices for ${if (lang == Lang.IT) "Italian" else "English"} (switch IT/EN above for the other).", color = Pawn.Muted, fontSize = 11.sp)
            if (id == EngineId.KOKORO) Text("On this phone Kokoro speaks Italian only; English sentences go to the next engine.", color = Pawn.Muted, fontSize = 11.sp)
            voices.forEach { info ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        onVoice { if (id == EngineId.GOOGLE && lang == Lang.EN) it.copy(voiceEn = info.id) else it.copy(voice = info.id) }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = info.id == selectedId || (selectedId == null && info == voices.first()), onClick = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(info.name, color = Pawn.Text, fontSize = 14.sp)
                        Text(info.traits, color = Pawn.Muted, fontSize = 11.sp)
                    }
                }
            }
            Text("Speed %.2f".format(v.speed), color = Pawn.Text, fontSize = 12.sp)
            Slider(value = v.speed, onValueChange = { s -> onVoice { it.copy(speed = (s * 20).toInt() / 20f) } }, valueRange = 0.7f..1.4f)
            if (id == EngineId.GOOGLE) {
                Text("Pitch %.2f".format(v.pitch), color = Pawn.Text, fontSize = 12.sp)
                Slider(value = v.pitch, onValueChange = { p -> onVoice { it.copy(pitch = (p * 20).toInt() / 20f) } }, valueRange = 0.7f..1.3f)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onPlay, enabled = !busy) { Text("Play this voice") }
        }
        result?.let { Text(it, color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
}
