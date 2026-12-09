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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.audio.Headset
import com.pawnai.assistant.ui.Pawn

/** Where the app is. A fixed two-level tree: Console → Settings → one page. */
enum class Route(val title: String, val parent: Route?) {
    CONSOLE("Console", null),
    TIMER_DETAIL("Timer", CONSOLE),
    TRANSCRIPT("Transcript", CONSOLE),
    HISTORY("Recordings", CONSOLE),
    INSIGHTS("Places", CONSOLE),
    SETTINGS("Settings", CONSOLE),
    SERVER("Pawn server", SETTINGS),
    PHONE_BRIDGE("Phone bridge", SETTINGS),
    VOICE("Voice", SETTINGS),
    LANGUAGE("Language", SETTINGS),
    BRAIN("Brain", SETTINGS),
    AUDIO("Audio & session", SETTINGS),
    PLAYBACK("Playback", SETTINGS),
    RECORDING("Recording", SETTINGS),
    AMBIENT("Ambient recording", SETTINGS),
    SENSORS("Sensors & places", SETTINGS),
    HANDS_FREE("Hands-free & assistant", SETTINGS),
    DIAGNOSTICS("Diagnostics", SETTINGS),
}

/** A settings page: HUD-style header with a back arrow, then the page body filling the rest. */
@Composable
fun SettingsScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Pawn.Void)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹", color = Pawn.Cyan, fontSize = 26.sp) }
            Text(title.uppercase(), color = Pawn.Cyan, fontFamily = FontFamily.Monospace, letterSpacing = 4.sp)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text.uppercase(), color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 3.sp,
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
            Text(summary, color = if (warn) Pawn.Amber else Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", color = Pawn.CyanDim, fontSize = 22.sp)
    }
}

/** The gear's page: every configurable thing, grouped, with diagnostics tucked under Advanced. */
@Composable
fun SettingsHome(app: PawnApp, handsFree: Boolean, isAssistant: Boolean, version: String, onOpen: (Route) -> Unit) {
    val voice by app.voiceSettings.config.collectAsState()
    val mode by app.sessionPrefs.mode.collectAsState()
    val phoneMic by app.sessionPrefs.btPhoneMic.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    val server = app.brain.server

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader("Connection")
        SettingsRow(
            Route.SERVER.title,
            if (!server.configured) "not set" else server.url.removePrefix("http://").removePrefix("https://") +
                if (server.hasToken) " · token set" else " · no token",
            warn = !server.configured,
        ) { onOpen(Route.SERVER) }
        val bridge by app.bridgeSettings.state.collectAsState()
        SettingsRow(
            Route.PHONE_BRIDGE.title,
            when {
                !bridge.registered -> "off · not registered"
                !bridge.enabled -> "off"
                bridge.categories.isEmpty() -> "on · nothing selected"
                else -> "sharing " + bridge.categories.joinToString(", ") { it.wire }
            },
        ) { onOpen(Route.PHONE_BRIDGE) }

        SectionHeader("Talking")
        SettingsRow(
            Route.VOICE.title,
            voice.chain.joinToString(" → ") { it.title }.ifEmpty { "no voice enabled" },
            warn = voice.chain.isEmpty(),
        ) { onOpen(Route.VOICE) }
        val lang by app.language.state.collectAsState()
        SettingsRow(
            Route.LANGUAGE.title,
            lang.allowed.joinToString(", ") { it.code } + " · " +
                if (lang.mode == com.pawnai.assistant.sdk.LanguageControl.AUTO) "automatic" else "only ${lang.mode}",
        ) { onOpen(Route.LANGUAGE) }
        val brain by app.brainSettings.config.collectAsState()
        SettingsRow(
            Route.BRAIN.title,
            brain.chain.joinToString(" → ") { it.title }.ifEmpty { "local skills only" } +
                if (brain.pawnModel.isNotBlank()) " · ${brain.pawnModel}" else "",
            warn = brain.chain.isEmpty(),
        ) { onOpen(Route.BRAIN) }
        val btMic = headset?.kind == Headset.Kind.BLUETOOTH && headset?.hasMic == true
        SettingsRow(
            Route.AUDIO.title,
            mode.label + if (btMic) (if (phoneMic) " · phone mic" else " · headset mic") else "",
        ) { onOpen(Route.AUDIO) }
        val playback by app.playbackSettings.config.collectAsState()
        SettingsRow(
            Route.PLAYBACK.title,
            "volume ${playback.volume} %" + if (playback.presets.isNotEmpty()) " · ${playback.presets.size} radio presets" else "",
        ) { onOpen(Route.PLAYBACK) }
        val rec by app.recorderSettings.state.collectAsState()
        SettingsRow(
            Route.RECORDING.title,
            if (rec.hasS3()) "${rec.bucket} · ${rec.topic} · ${rec.chunkSeconds} s chunks" else "on the phone only (no S3)",
        ) { onOpen(Route.RECORDING) }
        val ambientOn by app.ambient.on.collectAsState()
        SettingsRow(
            Route.AMBIENT.title,
            if (ambientOn) "on · keeps only real conversations" else "off",
        ) { onOpen(Route.AMBIENT) }
        val sensorsOn by app.sensors.settings.collectAsState()
        SettingsRow(
            Route.SENSORS.title,
            if (sensorsOn.enabled) "on · location, motion, steps" else "off · parking marks still work",
        ) { onOpen(Route.SENSORS) }
        SettingsRow(
            Route.HANDS_FREE.title,
            (if (handsFree) "wake word on" else "wake word off") + " · " + if (isAssistant) "assistant ✓" else "not the phone's assistant",
            warn = !isAssistant,
        ) { onOpen(Route.HANDS_FREE) }

        SectionHeader("Advanced")
        SettingsRow(Route.DIAGNOSTICS.title, "audio test, probes & log") { onOpen(Route.DIAGNOSTICS) }

        Text(
            "Pawn $version", color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
            modifier = Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally),
        )
    }
}
