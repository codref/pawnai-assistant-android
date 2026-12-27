package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader

/** Enabled languages, the default, and the lock ("parla in inglese" / "lingua automatica" by voice). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LanguageSettingsScreen(app: AppContainer) {
    val language = app.language
    val s by language.state.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Languages")
        HudText("The languages Pawn may hear and answer in. Commands are understood in Italian and English; in other " +
                "languages Pawn relies on the brain backends, and local replies are in English unless phrasing is on.", color = Pawn.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Lang.entries.forEach { l ->
                HudChoice(l.nativeName, l in s.allowed) { language.setAllowed(l, l !in s.allowed) }
            }
        }

        SectionHeader("Default")
        HudText("Used when nothing else decides: a new session in automatic mode.", color = Pawn.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            s.allowed.forEach { l ->
                HudChoice(l.nativeName, s.allowed.first() == l) { language.setDefault(l) }
            }
        }

        SectionHeader("Mode")
        HudText("Automatic follows the language you speak (it needs remote speech recognition to switch on its own; " +
                "on-device recognition hears the last language). Say \"parla in inglese\" or \"lingua automatica\" to change it by voice.", color = Pawn.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HudChoice("automatic", s.mode == LanguageControl.AUTO) { language.setMode(LanguageControl.AUTO) }
            s.allowed.forEach { l ->
                HudChoice("only ${l.nativeName}", s.mode == l.code) { language.setMode(l.code) }
            }
        }
        HudText("now → ${s.current.nativeName}", style = HudType.small)
    }
}
