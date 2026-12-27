package com.pawnai.assistant.voice

import android.media.AudioAttributes
import android.speech.tts.Voice
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.SpeakerRoute
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudField
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudRadio
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudSmallShape
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudTinyShape
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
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
fun VoiceSetupScreen(app: AppContainer) {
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
        HudText("Pawn speaks with the first voice in this list that can. When it can't (server unreachable, " +
                "model missing, a language it doesn't speak), the next one takes over for that sentence.", color = Pawn.Muted)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Lang.IT, Lang.EN).forEach { l ->
                HudChoice(l.name, lang == l) { lang = l; text = SAMPLE.getValue(l) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TestPath.entries.forEach { p -> HudChoice(p.label, path == p) { path = p } }
        }
        HudField(text, { text = it }, Modifier.fillMaxWidth(), label = "Test sentence", maxLines = 4)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            HudButton("Speak as Pawn would", enabled = !busy) { play(null) }
            HudButton("Stop", quiet = true) { output.stop() }
        }
        if (chainResult.isNotEmpty()) HudText(chainResult, style = HudType.small)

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
            .border(1.dp, if (enabled) Pawn.CyanDim else Pawn.Muted.copy(alpha = 0.3f), HudSmallShape)
            .background(Pawn.Panel, HudSmallShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudText("$rank", color = if (enabled) Pawn.Cyan else Pawn.Muted, modifier = Modifier.width(28.dp), style = HudType.display)
            Column(Modifier.weight(1f)) {
                HudText(id.title)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(8.dp).background(if (status == null) Pawn.Speak else Pawn.Amber, HudTinyShape))
                    HudText(" " + (status ?: "ready"), color = Pawn.Muted, style = HudType.small)
                }
            }
            HudIconButton(HudIcons.Up, "Earlier", enabled = rank > 1) { onMove(-1) }
            HudIconButton(HudIcons.Down, "Later", enabled = rank < config.order.size) { onMove(1) }
            HudToggle(checked = enabled, onChange = onEnable)
        }
        HudText(id.blurb, color = Pawn.Muted, style = HudType.small)
        Row(Modifier.fillMaxWidth().clickable(onClick = onExpand), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                HudText(selected?.name ?: "default", color = Pawn.Cyan)
                HudText(listOfNotNull(selected?.traits, "speed %.2f".format(v.speed), if (id == EngineId.GOOGLE) "pitch %.2f".format(v.pitch) else null)
                        .joinToString(" · "), color = Pawn.Muted, style = HudType.small)
            }
            HudIcon(if (expanded) HudIcons.Up else HudIcons.Down, null, tint = Pawn.Cyan)
        }
        if (expanded) {
            if (id == EngineId.GOOGLE) HudText("Voices for ${if (lang == Lang.IT) "Italian" else "English"} (switch IT/EN above for the other).", color = Pawn.Muted, style = HudType.small)
            if (id == EngineId.KOKORO) HudText("On this phone Kokoro speaks Italian only; English sentences go to the next engine.", color = Pawn.Muted, style = HudType.small)
            voices.forEach { info ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        onVoice { if (id == EngineId.GOOGLE && lang == Lang.EN) it.copy(voiceEn = info.id) else it.copy(voice = info.id) }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HudRadio(selected = info.id == selectedId || (selectedId == null && info == voices.first()), onClick = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        HudText(info.name)
                        HudText(info.traits, color = Pawn.Muted, style = HudType.small)
                    }
                }
            }
            HudText("Speed %.2f".format(v.speed), style = HudType.small)
            HudSlider(value = v.speed, onValueChange = { s -> onVoice { it.copy(speed = (s * 20).toInt() / 20f) } }, valueRange = 0.7f..1.4f)
            if (id == EngineId.GOOGLE) {
                HudText("Pitch %.2f".format(v.pitch), style = HudType.small)
                HudSlider(value = v.pitch, onValueChange = { p -> onVoice { it.copy(pitch = (p * 20).toInt() / 20f) } }, valueRange = 0.7f..1.3f)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudButton("Play this voice", enabled = !busy, onClick = onPlay)
        }
        result?.let { HudText(it, style = HudType.small) }
    }
}
