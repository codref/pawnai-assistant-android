package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.Headset
import com.pawnai.assistant.handsfree.HandsFree
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.ui.NeonTitle
import com.pawnai.assistant.ui.Pawn
import com.pawnai.assistant.ui.PawnMono
import com.pawnai.assistant.ui.nav.SettingsPage

/** A settings page: HUD-style header with a back arrow, then the page body filling the rest. */
@Composable
fun SettingsScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Pawn.Void)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹", color = Pawn.Cyan, fontSize = 26.sp) }
            NeonTitle(title.uppercase(), 16.sp)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text.uppercase(), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp, letterSpacing = 3.sp,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
    )
}

/** One entry in the settings list; [summary] shows the current value so nothing has to be opened to check it. */
@Composable
fun SettingsRow(title: String, summary: String, warn: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Pawn.Panel, CutCornerShape(topEnd = 12.dp))
            .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Pawn.Text)
            Text(summary, color = if (warn) Pawn.Amber else Pawn.Muted, fontFamily = PawnMono, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", color = Pawn.CyanDim, fontSize = 22.sp)
    }
}

/** The gear's page: every configurable thing, grouped, with diagnostics tucked under Advanced. */
@Composable
fun SettingsHome(app: AppContainer, isAssistant: Boolean, onOpen: (SettingsPage) -> Unit) {
    val handsFree by HandsFree.on.collectAsState()
    val context = LocalContext.current
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    val voice by app.voiceSettings.config.collectAsState()
    val mode by app.sessionPrefs.mode.collectAsState()
    val phoneMic by app.sessionPrefs.btPhoneMic.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    val server = app.server

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader("Connection")
        SettingsRow(
            SettingsPage.SERVER.title,
            if (!server.configured) "not set" else server.url.removePrefix("http://").removePrefix("https://") +
                if (server.hasToken) " · token set" else " · no token",
            warn = !server.configured,
        ) { onOpen(SettingsPage.SERVER) }
        val bridge by app.bridgeSettings.state.collectAsState()
        SettingsRow(
            SettingsPage.PHONE_BRIDGE.title,
            when {
                !bridge.registered -> "off · not registered"
                !bridge.enabled -> "off"
                bridge.categories.isEmpty() -> "on · nothing selected"
                else -> "sharing " + bridge.categories.joinToString(", ") { it.wire }
            },
        ) { onOpen(SettingsPage.PHONE_BRIDGE) }

        SectionHeader("Talking")
        SettingsRow(
            SettingsPage.VOICE.title,
            voice.chain.joinToString(" → ") { it.title }.ifEmpty { "no voice enabled" },
            warn = voice.chain.isEmpty(),
        ) { onOpen(SettingsPage.VOICE) }
        val lang by app.language.state.collectAsState()
        SettingsRow(
            SettingsPage.LANGUAGE.title,
            lang.allowed.joinToString(", ") { it.code } + " · " +
                if (lang.mode == LanguageControl.AUTO) "automatic" else "only ${lang.mode}",
        ) { onOpen(SettingsPage.LANGUAGE) }
        val brain by app.brainSettings.config.collectAsState()
        SettingsRow(
            SettingsPage.BRAIN.title,
            brain.chain.joinToString(" → ") { it.title }.ifEmpty { "local skills only" } +
                if (brain.pawnModel.isNotBlank()) " · ${brain.pawnModel}" else "",
            warn = brain.chain.isEmpty(),
        ) { onOpen(SettingsPage.BRAIN) }
        val btMic = headset?.kind == Headset.Kind.BLUETOOTH && headset?.hasMic == true
        SettingsRow(
            SettingsPage.AUDIO.title,
            mode.label + if (btMic) (if (phoneMic) " · phone mic" else " · headset mic") else "",
        ) { onOpen(SettingsPage.AUDIO) }
        val playback by app.playbackSettings.config.collectAsState()
        SettingsRow(
            SettingsPage.PLAYBACK.title,
            "volume ${playback.volume} %" + if (playback.presets.isNotEmpty()) " · ${playback.presets.size} radio presets" else "",
        ) { onOpen(SettingsPage.PLAYBACK) }
        val rec by app.recorderSettings.state.collectAsState()
        SettingsRow(
            SettingsPage.RECORDING.title,
            if (rec.hasS3()) "${rec.bucket} · ${rec.topic} · ${rec.chunkSeconds} s chunks" else "on the phone only (no S3)",
        ) { onOpen(SettingsPage.RECORDING) }
        val ambientOn by app.ambient.on.collectAsState()
        SettingsRow(
            SettingsPage.AMBIENT.title,
            if (ambientOn) "on · keeps only real conversations" else "off",
        ) { onOpen(SettingsPage.AMBIENT) }
        val sensorsOn by app.sensors.settings.collectAsState()
        SettingsRow(
            SettingsPage.SENSORS.title,
            if (sensorsOn.enabled) "on · location, motion, steps" else "off · parking marks still work",
        ) { onOpen(SettingsPage.SENSORS) }
        SettingsRow(
            SettingsPage.HANDS_FREE.title,
            (if (handsFree) "wake word on" else "wake word off") + " · " + if (isAssistant) "assistant ✓" else "not the phone's assistant",
            warn = !isAssistant,
        ) { onOpen(SettingsPage.HANDS_FREE) }

        SectionHeader("Advanced")
        SettingsRow(SettingsPage.DIAGNOSTICS.title, "audio test, probes & log") { onOpen(SettingsPage.DIAGNOSTICS) }

        Text(
            "Pawn $version", color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp,
            modifier = Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally),
        )
    }
}
