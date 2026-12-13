package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.ui.Pawn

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
                Text("Listen for \"hey pawn\"", color = Pawn.Text)
                Text(
                    "Keeps the mic open in the background (about 20 mA). After a reboot, open the app once to bring it back. " +
                        "You can also tell Pawn \"turn on/off hands-free\".",
                    color = Pawn.Muted, fontSize = 13.sp,
                )
            }
            Switch(checked = handsFree, onCheckedChange = onHandsFree)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Centre the core", color = Pawn.Text)
                Text(
                    "While hands-free is on or Pawn is listening, the console shows the pawn core big in the middle. " +
                        "On the core: tap to talk, double tap to repeat, hold to end (or toggle hands-free), " +
                        "swipe sideways for the language, up for the chat, down for the compact console.",
                    color = Pawn.Muted, fontSize = 13.sp,
                )
            }
            Switch(checked = stage, onCheckedChange = onStage)
        }

        SectionHeader("Phone assistant")
        Text(
            if (isAssistant) "✓ Pawn is the phone's assistant" else "Pawn is not the phone's assistant",
            color = if (isAssistant) Pawn.Speak else Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp,
        )
        Text(
            "As the assistant, Pawn opens on long-press of home or power. Android only lets you change this " +
                "in its default-apps settings.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        OutlinedButton(onClick = onSetAssistant) { Text("Open default-apps settings") }
    }
}
