package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.SessionState

/** The voice console: presence ring, controls, status cards and the shared turn history. Typing lives on [ChatScreen]. */
@Composable
fun ConsoleScreen(
    turns: List<TurnEntry>,
    session: SessionState,
    llm: String?,
    isAssistant: Boolean,
    onSetAssistant: () -> Unit,
    onSettings: () -> Unit,
    handsFree: Boolean = false,
    onHandsFree: ((Boolean) -> Unit)? = null,
    onMic: (Lang) -> Unit,
    statusRow: @Composable () -> Unit = {},
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
    /** Enabled languages and the current one; a tap locks a language, a second tap goes back to auto. */
    languages: List<Lang> = listOf(Lang.IT, Lang.EN),
    lang: Lang = Lang.IT,
    locked: Boolean = false,
    onLang: (Lang?) -> Unit = {},
    /** `● REC`: open the New-take sheet (null hides the control row). While [recording] it pulses. */
    onRecord: (() -> Unit)? = null,
    recording: Boolean = false,
    /** The recorded takes (history). */
    onHistory: (() -> Unit)? = null,
    /** Places / insights; [placesOn] fills the chip while location tracking logs. */
    onPlaces: (() -> Unit)? = null,
    placesOn: Boolean = false,
    /** Ambient listening switch on the control row. */
    ambientOn: Boolean = false,
    onAmbient: ((Boolean) -> Unit)? = null,
    /** Opens the typed Chat page (also reachable by swiping left). */
    onChat: (() -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) listState.animateScrollToItem(turns.size - 1) }

    Column(
        Modifier.fillMaxSize().background(Pawn.Void).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Presence(Modifier.size(72.dp).clickable { onMic(lang) }, session)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("PAWN", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, fontSize = 22.sp, letterSpacing = 6.sp)
                Text(
                    if (session == SessionState.Idle) "tap the ring to talk · ${turns.size} turns" + (llm?.let { " · $it" } ?: "")
                    else statusLine(session),
                    color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
                val live = when (session) {
                    is SessionState.Listening -> session.partial
                    is SessionState.Thinking -> session.text
                    else -> ""
                }
                if (live.isNotEmpty()) Text("› $live", color = Pawn.Text, fontSize = 14.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = onSettings) {
                    Text("⚙", color = Pawn.Cyan, fontSize = 24.sp)
                }
                if (onHandsFree != null) {
                    Switch(
                        checked = handsFree,
                        onCheckedChange = onHandsFree,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Pawn.Void,
                            checkedTrackColor = Pawn.Speak,
                            uncheckedThumbColor = Pawn.Muted,
                            uncheckedTrackColor = Pawn.Panel,
                            uncheckedBorderColor = Pawn.CyanDim,
                        ),
                    )
                    Text(
                        "hands-free",
                        color = if (handsFree) Pawn.Speak else Pawn.Muted,
                        fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                    )
                }
            }
        }
        if (onRecord != null || onAmbient != null) ControlDeck(onRecord, recording, onHistory, onPlaces, placesOn, ambientOn, onAmbient)
        // Status, recording and ambient cards scroll on their own. With no conversation yet they take all the
        // free space; once there are turns they are capped so the conversation stays visible.
        val maxStatus = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
        val statusSize = if (turns.isEmpty()) Modifier.weight(1f) else Modifier.heightIn(max = maxStatus)
        Column(Modifier.fillMaxWidth().then(statusSize).verticalScroll(rememberScrollState())) {
            statusRow()
        }
        if (!isAssistant) {
            TextButton(onClick = onSetAssistant) {
                Text("Set Pawn as the phone's assistant (long-press home / power) ›", color = Pawn.Amber, fontSize = 13.sp)
            }
        }
        if (timers != null) {
            Spacer(Modifier.height(10.dp))
            ActiveTimersBar(timers, onTimerClick = onTimerClick)
        }
        if (turns.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(turns) { TurnCard(it, timers, onTimerClick) }
            }
        }
        Spacer(Modifier.height(12.dp))
        ConsoleFooter(languages, lang, locked, onLang, onChat)
    }
}

/** Bottom of the Console: the language chips (they set the voice language too) and the way to the Chat page. */
@Composable
fun LanguageChips(languages: List<Lang>, lang: Lang, locked: Boolean, onLang: (Lang?) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        languages.forEach { l ->
            FilterChip(
                selected = lang == l,
                onClick = { onLang(if (locked && lang == l) null else l) },
                label = { Text(l.code.uppercase() + if (locked && lang == l) " ·" else "") },
            )
            Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
private fun ConsoleFooter(languages: List<Lang>, lang: Lang, locked: Boolean, onLang: (Lang?) -> Unit, onChat: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LanguageChips(languages, lang, locked, onLang)
        Spacer(Modifier.weight(1f))
        if (onChat != null) HudChip("⌨ CHAT ›", Pawn.Cyan, onClick = onChat)
    }
}

/** The record / ambient controls under the header: always one tap away. */
@Composable
private fun ControlDeck(onRecord: (() -> Unit)?, recording: Boolean, onHistory: (() -> Unit)?, onPlaces: (() -> Unit)?, placesOn: Boolean, ambientOn: Boolean, onAmbient: ((Boolean) -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onRecord != null) {
            val blink = if (recording) rememberBlink() else 1f
            HudChip(
                "● REC",
                Pawn.Rec.copy(alpha = if (recording) blink.coerceAtLeast(0.55f) else 1f),
                filled = recording,
                onClick = onRecord,
            )
        }
        if (onHistory != null) {
            Spacer(Modifier.width(8.dp))
            HudChip("≡ TAKES", Pawn.Cyan, onClick = onHistory)
        }
        if (onPlaces != null) {
            Spacer(Modifier.width(8.dp))
            // Always shown: muted while location tracking is off, filled while it logs.
            HudChip("◎ PLACES", if (placesOn) Pawn.Cyan else Pawn.Muted, filled = placesOn, onClick = onPlaces)
        }
        Spacer(Modifier.weight(1f))
        if (onAmbient != null) {
            Text(
                "AMBIENT", color = if (ambientOn) Pawn.Cyan else Pawn.Muted,
                fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 2.sp,
            )
            Spacer(Modifier.width(6.dp))
            HudToggle(ambientOn, onAmbient, on = Pawn.Cyan)
        }
    }
}

@Composable
fun TurnCard(
    t: TurnEntry,
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(Pawn.Panel, CutCornerShape(topEnd = 12.dp))
            .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 12.dp))
            .padding(12.dp),
    ) {
        Text("› ${t.utterance}", color = Pawn.Text)
        Text(
            (if (t.voice) "🎙 " else "") + "${t.route.name.lowercase()} · ${t.intentId ?: t.skillId ?: "—"} · ${t.millis} ms",
            color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
        )
        if (t.reply.isNotEmpty()) Text(t.reply, color = Pawn.Speak, modifier = Modifier.padding(top = 4.dp))
        when (val c = t.card) {
            is Card.Countdown -> CountdownHud(c, timers, Modifier.padding(top = 6.dp), onTimerClick)
            is Card.Message -> MarkdownLite(
                c.body,
                Modifier.padding(top = 6.dp).fillMaxWidth()
                    .border(1.dp, Pawn.CyanDim.copy(alpha = 0.5f), CutCornerShape(topEnd = 8.dp))
                    .padding(8.dp),
            )
            null -> {}
        }
    }
}

