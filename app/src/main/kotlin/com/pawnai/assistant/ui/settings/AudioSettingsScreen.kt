package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.Headset
import com.pawnai.assistant.audio.ModePref
import com.pawnai.assistant.audio.SessionPrefs
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudRadio
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader

/** Session style (Auto / Speaker / Conversation), the detected headset, and the Bluetooth mic choice. */
@Composable
fun AudioSettingsScreen(app: AppContainer) {
    val prefs = app.sessionPrefs
    val mode by prefs.mode.collectAsState()
    val phoneMic by prefs.btPhoneMic.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Session style")
        HudText("Speaker: Pawn talks out loud from the phone. Conversation: Pawn talks in your headset. " +
                "Auto uses Conversation whenever a headset is connected, Speaker otherwise.", color = Pawn.Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ModePref.entries.forEach { m ->
                HudChoice(m.label, mode == m) { prefs.setMode(m) }
            }
        }
        val conversation = app.audioRoutes.conversational(mode)
        HudText("now → " + if (conversation) "conversation" else "speaker session", style = HudType.small)

        SectionHeader("Route")
        HudText("Which device Pawn talks and listens on. Auto takes the first headset, else the phone. Pick one to " +
                "keep using it while others are connected, or Phone to ignore headsets. The status row on the " +
                "console has the same menu.", color = Pawn.Muted)
        val routes = app.audioRoutes
        val choice by routes.choice.collectAsState()
        val connected by routes.connected.collectAsState()
        key(choice, connected) {
            routes.choices().forEach { c ->
                Row(
                    Modifier.fillMaxWidth().clickable { routes.choose(c.id) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HudRadio(selected = c.id == choice, onClick = { routes.choose(c.id) })
                    HudText(c.label)
                }
            }
        }
        if (routes.choiceMissing) HudText("The chosen headset is not connected: Auto is used meanwhile.", color = Pawn.Amber, style = HudType.small)
        HudText("in use → " + (headset?.label ?: "phone"), style = HudType.small)
        if (headset?.kind == Headset.Kind.BLUETOOTH && headset?.hasMic == true) {
            HudText("With the phone mic, Pawn listens through the phone and the headphones keep full-quality playback. " +
                    "With the headset mic, the headset hears you even with the phone in a pocket.", color = Pawn.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HudChoice("headset mic", !phoneMic) { prefs.setBtPhoneMic(false) }
                HudChoice("phone mic", phoneMic) { prefs.setBtPhoneMic(true) }
            }
        }
        if (headset?.hasMic == true) {
            SectionHeader("Headset mic gain")
            val gain by prefs.headsetMicGainDb.collectAsState()
            HudText("+%.0f dB · digital boost for the headset's own mic (Diagnostics → audio test shows the level live)".format(gain), color = Pawn.Muted, style = HudType.small)
            HudSlider(value = gain, onValueChange = { prefs.setHeadsetMicGainDb(Math.round(it).toFloat()) }, valueRange = 0f..com.pawnai.assistant.audio.SessionPrefs.MAX_GAIN_DB, steps = SessionPrefs.MAX_GAIN_DB.toInt() - 1)
        }
    }
}
