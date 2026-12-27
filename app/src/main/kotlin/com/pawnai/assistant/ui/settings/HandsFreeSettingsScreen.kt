package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader

/** The "hey pawn" wake word and the phone's assistant role (long-press home / power). */
@Composable
fun HandsFreeSettingsScreen(
    handsFree: Boolean,
    onHandsFree: (Boolean) -> Unit,
    isAssistant: Boolean,
    onSetAssistant: () -> Unit,
    stage: Boolean = true,
    onStage: (Boolean) -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Wake word")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                HudText("Listen for \"hey pawn\"")
                HudText("Keeps the mic open in the background (about 20 mA). After a reboot, open the app once to bring it back. " +
                        "You can also tell Pawn \"turn on/off hands-free\".", color = Pawn.Muted)
            }
            HudToggle(checked = handsFree, onChange = onHandsFree)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                HudText("Centre the core")
                HudText("While hands-free is on or Pawn is listening, the console shows the pawn core big in the middle. " +
                        "On the core: tap to talk, double tap to repeat, hold to end (or toggle hands-free), " +
                        "swipe sideways for the language, up for the chat, down for the compact console.", color = Pawn.Muted)
            }
            HudToggle(checked = stage, onChange = onStage)
        }

        SectionHeader("Phone assistant")
        HudText(if (isAssistant) "Pawn is the phone's assistant" else "Pawn is not the phone's assistant", color = if (isAssistant) Pawn.Speak else Pawn.Amber, style = HudType.small)
        HudText("As the assistant, Pawn opens on long-press of home or power. Android only lets you change this " +
                "in its default-apps settings.", color = Pawn.Muted)
        HudButton("Open default-apps settings", onClick = onSetAssistant)
    }
}
