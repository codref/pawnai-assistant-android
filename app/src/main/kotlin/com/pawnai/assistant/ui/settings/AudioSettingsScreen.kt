package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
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
            color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp,
        )

        SectionHeader("Route")
        Text(
            "Which device Pawn talks and listens on. Auto takes the first headset, else the phone. Pick one to " +
                "keep using it while others are connected, or Phone to ignore headsets. The status row on the " +
                "console has the same menu.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        val routes = app.audioRoutes
        val choice by routes.choice.collectAsState()
        val connected by routes.connected.collectAsState()
        androidx.compose.runtime.key(choice, connected) {
            routes.choices().forEach { c ->
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth().clickable { routes.choose(c.id) },
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(selected = c.id == choice, onClick = { routes.choose(c.id) })
                    Text(c.label, color = Pawn.Text, fontSize = 14.sp)
                }
            }
        }
        if (routes.choiceMissing) Text("The chosen headset is not connected: Auto is used meanwhile.", color = Pawn.Amber, fontSize = 12.sp)
        Text("in use → " + (headset?.label ?: "phone"), color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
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
        if (headset?.hasMic == true) {
            SectionHeader("Headset mic gain")
            val gain by prefs.headsetMicGainDb.collectAsState()
            Text("+%.0f dB · digital boost for the headset's own mic (Diagnostics → audio test shows the level live)".format(gain), color = Pawn.Muted, fontSize = 12.sp)
            androidx.compose.material3.Slider(
                value = gain, onValueChange = { prefs.setHeadsetMicGainDb(Math.round(it).toFloat()) },
                valueRange = 0f..com.pawnai.assistant.audio.SessionPrefs.MAX_GAIN_DB,
                steps = com.pawnai.assistant.audio.SessionPrefs.MAX_GAIN_DB.toInt() - 1,
            )
        }
    }
}
