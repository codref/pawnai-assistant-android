package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.Headset
import com.pawnai.assistant.handsfree.HandsFree
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.hudPanel
import com.pawnai.assistant.ui.nav.SettingsPage

/** One entry in the settings list; [summary] shows the current value so nothing has to be opened to check it. */
@Composable
fun SettingsRow(title: String, summary: String, icon: ImageVector, warn: Boolean = false, onClick: () -> Unit) = HudRow(
    title, Modifier.hudPanel(), subtitle = summary, subtitleColor = if (warn) Pawn.Amber else Pawn.Muted,
    leading = { HudIcon(icon, null, Modifier.padding(start = Space.m), tint = if (warn) Pawn.Amber else Pawn.Cyan) },
    trailing = { HudIcon(HudIcons.Chevron, null, Modifier.padding(end = Space.m), tint = Pawn.CyanDim) },
    onClick = onClick,
)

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
            SettingsPage.SERVER.title, icon = HudIcons.Link, summary =
            if (!server.configured) "not set" else server.url.removePrefix("http://").removePrefix("https://") +
                if (server.hasToken) " · token set" else " · no token",
            warn = !server.configured,
        ) { onOpen(SettingsPage.SERVER) }
        val bridge by app.bridgeSettings.state.collectAsState()
        SettingsRow(
            SettingsPage.PHONE_BRIDGE.title, icon = HudIcons.Phone, summary =
            when {
                !bridge.registered -> "off · not registered"
                !bridge.enabled -> "off"
                bridge.categories.isEmpty() -> "on · nothing selected"
                else -> "sharing " + bridge.categories.joinToString(", ") { it.wire }
            },
        ) { onOpen(SettingsPage.PHONE_BRIDGE) }

        SectionHeader("Talking")
        SettingsRow(
            SettingsPage.VOICE.title, icon = HudIcons.Speaker, summary =
            voice.chain.joinToString(" → ") { it.title }.ifEmpty { "no voice enabled" },
            warn = voice.chain.isEmpty(),
        ) { onOpen(SettingsPage.VOICE) }
        val lang by app.language.state.collectAsState()
        SettingsRow(
            SettingsPage.LANGUAGE.title, icon = HudIcons.Quote, summary =
            lang.allowed.joinToString(", ") { it.code } + " · " +
                if (lang.mode == LanguageControl.AUTO) "automatic" else "only ${lang.mode}",
        ) { onOpen(SettingsPage.LANGUAGE) }
        val brain by app.brainSettings.config.collectAsState()
        SettingsRow(
            SettingsPage.BRAIN.title, icon = HudIcons.Insight, summary =
            brain.chain.joinToString(" → ") { it.title }.ifEmpty { "local skills only" } +
                if (brain.pawnModel.isNotBlank()) " · ${brain.pawnModel}" else "",
            warn = brain.chain.isEmpty(),
        ) { onOpen(SettingsPage.BRAIN) }
        val btMic = headset?.kind == Headset.Kind.BLUETOOTH && headset?.hasMic == true
        SettingsRow(
            SettingsPage.AUDIO.title, icon = HudIcons.Headphones, summary =
            mode.label + if (btMic) (if (phoneMic) " · phone mic" else " · headset mic") else "",
        ) { onOpen(SettingsPage.AUDIO) }
        val playback by app.playbackSettings.config.collectAsState()
        SettingsRow(
            SettingsPage.PLAYBACK.title, icon = HudIcons.Music, summary =
            "volume ${playback.volume} %" + if (playback.presets.isNotEmpty()) " · ${playback.presets.size} radio presets" else "",
        ) { onOpen(SettingsPage.PLAYBACK) }
        val rec by app.recorderSettings.state.collectAsState()
        SettingsRow(
            SettingsPage.RECORDING.title, icon = HudIcons.Record, summary =
            if (rec.hasS3()) "${rec.bucket} · ${rec.topic} · ${rec.chunkSeconds} s chunks" else "on the phone only (no S3)",
        ) { onOpen(SettingsPage.RECORDING) }
        val ambientOn by app.ambient.on.collectAsState()
        SettingsRow(
            SettingsPage.AMBIENT.title, icon = HudIcons.Wave, summary =
            if (ambientOn) "on · keeps only real conversations" else "off",
        ) { onOpen(SettingsPage.AMBIENT) }
        val sensorsOn by app.sensors.settings.collectAsState()
        SettingsRow(
            SettingsPage.SENSORS.title, icon = HudIcons.Place, summary =
            if (sensorsOn.enabled) "on · location, motion, steps" else "off · parking marks still work",
        ) { onOpen(SettingsPage.SENSORS) }
        SettingsRow(
            SettingsPage.HANDS_FREE.title, icon = HudIcons.Mic, summary =
            (if (handsFree) "wake word on" else "wake word off") + " · " + if (isAssistant) "phone's assistant" else "not the phone's assistant",
            warn = !isAssistant,
        ) { onOpen(SettingsPage.HANDS_FREE) }

        SectionHeader("Advanced")
        SettingsRow(SettingsPage.DIAGNOSTICS.title, "audio test, probes & log", HudIcons.Wave) { onOpen(SettingsPage.DIAGNOSTICS) }

        HudText("Pawn $version", color = Pawn.Muted, modifier = Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally), style = HudType.small)
    }
}
