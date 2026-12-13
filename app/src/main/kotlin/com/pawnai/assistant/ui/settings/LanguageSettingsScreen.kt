package com.pawnai.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.ui.Pawn

/** Enabled languages, the default, and the lock ("parla in inglese" / "lingua automatica" by voice). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LanguageSettingsScreen(app: PawnApp) {
    val language = app.language
    val s by language.state.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader("Languages")
        Text(
            "The languages Pawn may hear and answer in. Commands are understood in Italian and English; in other " +
                "languages Pawn relies on the brain backends, and local replies are in English unless phrasing is on.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Lang.entries.forEach { l ->
                FilterChip(selected = l in s.allowed, onClick = { language.setAllowed(l, l !in s.allowed) }, label = { Text(l.nativeName) })
            }
        }

        SectionHeader("Default")
        Text("Used when nothing else decides: a new session in automatic mode.", color = Pawn.Muted, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            s.allowed.forEach { l ->
                FilterChip(selected = s.allowed.first() == l, onClick = { language.setDefault(l) }, label = { Text(l.nativeName) })
            }
        }

        SectionHeader("Mode")
        Text(
            "Automatic follows the language you speak (it needs remote speech recognition to switch on its own; " +
                "on-device recognition hears the last language). Say \"parla in inglese\" or \"lingua automatica\" to change it by voice.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = s.mode == LanguageControl.AUTO, onClick = { language.setMode(LanguageControl.AUTO) },
                label = { Text("automatic") },
            )
            s.allowed.forEach { l ->
                FilterChip(selected = s.mode == l.code, onClick = { language.setMode(l.code) }, label = { Text("only ${l.nativeName}") })
            }
        }
        Text("now → ${s.current.nativeName}", color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
    }
}
