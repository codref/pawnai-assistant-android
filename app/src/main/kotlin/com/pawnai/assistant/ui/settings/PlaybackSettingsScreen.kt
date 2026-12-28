package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.playback.Downloads
import com.pawnai.assistant.playback.PlaybackSettings
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudField
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudSwitchRow
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.player.SoundControls
import com.pawnai.assistant.widget.PlayerWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Volume, sound, what is kept on the phone, and the radio's presets, default station and preferred country. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaybackSettingsScreen(app: AppContainer) {
    val settings = app.playbackSettings
    val c by settings.config.collectAsState()
    var presets by remember { mutableStateOf(PlaybackSettings.formatPresets(c.presets)) }
    var default by remember { mutableStateOf(c.defaultStation) }
    var prefer by remember { mutableStateOf(c.prefer.joinToString(", ")) }
    val scope = rememberCoroutineScope()
    var volume by remember { mutableStateOf(c.volume.toFloat()) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Volume")
        HudText("Library and radio. Playback drops to a sixth while Pawn listens, thinks or speaks.", color = Pawn.Muted)
        HudSlider(value = volume, onValueChange = { volume = it }, valueRange = 0f..100f, onDone = { app.playback.setVolume(volume.toInt()) })
        HudText("${volume.toInt()} %", style = HudType.small)

        SectionHeader("Sound")
        SoundControls(app)

        SectionHeader("On this phone")
        HudSwitchRow("Download on Wi-Fi only", c.downloadOnWifiOnly, { settings.setDownloadOnWifiOnly(it); app.downloads.setWifiOnly(it) })
        var stored by remember { mutableStateOf<Pair<Long, Long>?>(null) }
        var cleared by remember { mutableIntStateOf(0) }
        val saved by app.downloads.items.collectAsState()
        LaunchedEffect(cleared, saved.values.count { it.done }) { stored = withContext(Dispatchers.IO) { app.audioStore.recentBytes to app.audioStore.downloadedBytes } }
        HudText("Downloads: ${size(stored?.second)}. Played lately: ${size(stored?.first)}, kept so it starts at once and survives a gap in the signal.", color = Pawn.Muted, style = HudType.small)
        HudText("Keep up to (from the next start)")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) { listOf(256, 512, 1024, 2048, 4096).forEach { mb -> HudChoice(size(mb * 1024L * 1024), c.cacheMb == mb) { settings.setCacheMb(mb) } } }
        HudButton("Forget what was played lately", color = Pawn.Muted, icon = HudIcons.Trash) { scope.launch { withContext(Dispatchers.IO) { app.audioStore.clearRecent() }; cleared++ } }

        if (PlayerWidget.canAdd(app)) {
            SectionHeader("Home screen")
            HudButton("Add the player widget", icon = HudIcons.Plus) { PlayerWidget.add(app) }
        }

        SectionHeader("By voice")
        HudText("\"Metti la mia musica in ordine casuale\", \"mi piace\", \"aggiungi questa canzone alla playlist relax\", \"spegni la musica tra venti minuti\", " +
                "\"metti il podcast…\", \"velocità uno e mezzo\", \"riproduci qui\".", color = Pawn.Muted, style = HudType.small)

        SectionHeader("Radio")
        HudText("Stations come from TuneIn. Say \"metti radio deejay\" or \"accendi la radio\" (the last station, else the default).", color = Pawn.Muted)
        HudField(value = presets, onValueChange = { presets = it; settings.setPresets(it) }, label = "Presets: name = TuneIn id, one per line", placeholder = "deejay = s114685", modifier = Modifier.fillMaxWidth(), minLines = 3)
        HudText("A preset name needs no \"radio\" in front (\"metti deejay\"). Ids look like s123456 (tunein.com station URLs end with them).", color = Pawn.Muted, style = HudType.small)
        HudField(value = default, onValueChange = { default = it; settings.setDefaultStation(it) }, label = "Default station", singleLine = true, modifier = Modifier.fillMaxWidth())
        HudField(value = prefer, onValueChange = { prefer = it; settings.setPrefer(it) }, label = "Prefer stations from (comma-separated)", singleLine = true, modifier = Modifier.fillMaxWidth())
        HudText("TuneIn search is not localised: hits whose location or language contain one of these are tried first.", color = Pawn.Muted, style = HudType.small)
        settings.last()?.let { HudText("last station → ${it.name}", style = HudType.small) }
    }
}

private fun size(bytes: Long?): String {
    val mb = (bytes ?: return "…") / (1024.0 * 1024)
    return if (mb >= 1000) "%.1f GB".format(mb / 1024).replace(".0", "").replace(",0", "") else "${mb.toInt()} MB"
}
