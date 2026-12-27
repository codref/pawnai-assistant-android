package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.playback.PlaybackSettings
import com.pawnai.assistant.ui.hud.HudField
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader

/** Volume for the library and the radio, and the radio's presets, default station and preferred country. */
@Composable
fun PlaybackSettingsScreen(app: AppContainer) {
    val settings = app.playbackSettings
    val c by settings.config.collectAsState()
    var presets by remember { mutableStateOf(PlaybackSettings.formatPresets(c.presets)) }
    var default by remember { mutableStateOf(c.defaultStation) }
    var prefer by remember { mutableStateOf(c.prefer.joinToString(", ")) }
    var volume by remember { mutableStateOf(c.volume.toFloat()) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Volume")
        HudText("Library and radio. Playback drops to a sixth while Pawn listens, thinks or speaks.", color = Pawn.Muted)
        HudSlider(value = volume, onValueChange = { volume = it }, valueRange = 0f..100f, onDone = { app.playback.setVolume(volume.toInt()) })
        HudText("${volume.toInt()} %", style = HudType.small)

        SectionHeader("Library")
        HudText("\"Metti la mia musica\", \"fammi ascoltare l'ultimo articolo\", \"riproduci la collezione jazz\": items come " +
                "from pawn-server's library and need this phone registered (Phone bridge). Progress is saved on the server.", color = Pawn.Muted)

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
