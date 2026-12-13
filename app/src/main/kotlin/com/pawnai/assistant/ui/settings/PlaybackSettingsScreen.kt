package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.playback.PlaybackSettings
import com.pawnai.assistant.ui.Pawn

/** Volume for the library and the radio, and the radio's presets, default station and preferred country. */
@Composable
fun PlaybackSettingsScreen(app: PawnApp) {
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
        Text(
            "Library and radio. Playback drops to a sixth while Pawn listens, thinks or speaks.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        Slider(
            value = volume, onValueChange = { volume = it }, valueRange = 0f..100f,
            onValueChangeFinished = { app.playback.setVolume(volume.toInt()) },
        )
        Text("${volume.toInt()} %", color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)

        SectionHeader("Library")
        Text(
            "\"Metti la mia musica\", \"fammi ascoltare l'ultimo articolo\", \"riproduci la collezione jazz\": items come " +
                "from pawn-server's library and need this phone registered (Phone bridge). Progress is saved on the server.",
            color = Pawn.Muted, fontSize = 13.sp,
        )

        SectionHeader("Radio")
        Text(
            "Stations come from TuneIn. Say \"metti radio deejay\" or \"accendi la radio\" (the last station, else the default).",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        OutlinedTextField(
            value = presets, onValueChange = { presets = it; settings.setPresets(it) },
            label = { Text("Presets: name = TuneIn id, one per line") },
            placeholder = { Text("deejay = s114685") },
            modifier = Modifier.fillMaxWidth(), minLines = 3,
        )
        Text(
            "A preset name needs no \"radio\" in front (\"metti deejay\"). Ids look like s123456 (tunein.com station URLs end with them).",
            color = Pawn.Muted, fontSize = 12.sp,
        )
        OutlinedTextField(
            value = default, onValueChange = { default = it; settings.setDefaultStation(it) },
            label = { Text("Default station") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = prefer, onValueChange = { prefer = it; settings.setPrefer(it) },
            label = { Text("Prefer stations from (comma-separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "TuneIn search is not localised: hits whose location or language contain one of these are tried first.",
            color = Pawn.Muted, fontSize = 12.sp,
        )
        settings.last()?.let { Text("last station → ${it.name}", color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp) }
    }
}
