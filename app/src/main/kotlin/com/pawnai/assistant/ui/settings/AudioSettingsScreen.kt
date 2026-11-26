package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.audio.Headset
import com.pawnai.assistant.audio.ModePref
import com.pawnai.assistant.ui.Pawn

/** Session style (Auto / Speaker / Conversation), the detected headset, and the Bluetooth mic choice. */
@Composable
fun AudioSettingsScreen(app: PawnApp) {
    val prefs = app.sessionPrefs
    val mode by prefs.mode.collectAsState()
    val phoneMic by prefs.btPhoneMic.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Session style")
        Text(
            "Speaker: Pawn talks out loud from the phone. Conversation: Pawn talks in your headset. " +
                "Auto uses Conversation whenever a headset is connected, Speaker otherwise.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ModePref.entries.forEach { m ->
                FilterChip(selected = mode == m, onClick = { prefs.setMode(m) }, label = { Text(m.label) })
            }
        }
        val conversation = app.audioRoutes.conversational(mode)
        Text(
            "now → " + if (conversation) "conversation" else "speaker session",
            color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
        )

        SectionHeader("Headset")
        Text(headset?.label ?: "none connected", color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        if (headset?.kind == Headset.Kind.BLUETOOTH && headset?.hasMic == true) {
            Text(
                "With the phone mic, Pawn listens through the phone and the headphones keep full-quality playback. " +
                    "With the headset mic, the headset hears you even with the phone in a pocket.",
                color = Pawn.Muted, fontSize = 13.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !phoneMic, onClick = { prefs.setBtPhoneMic(false) }, label = { Text("headset mic") })
                FilterChip(selected = phoneMic, onClick = { prefs.setBtPhoneMic(true) }, label = { Text("phone mic") })
            }
        }
    }
}
