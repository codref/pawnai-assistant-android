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

/** The voice console: presence ring, controls, status cards and the shared turn history. Typing lives on the Pawn deck ([com.pawnai.assistant.ui.pawn.PawnDeck]). */
@Composable
fun ConsoleScreen(
    turns: List<TurnEntry>,
    session: SessionState,
    isAssistant: Boolean,
    onSetAssistant: () -> Unit,
    onSettings: () -> Unit,
    handsFree: Boolean = false,
    onHandsFree: ((Boolean) -> Unit)? = null,
    onMic: (Lang) -> Unit,
    statusRow: @Composable () -> Unit = {},
    /** Shown under the top-bar buttons while idle: server health and ping. */
    diagnostics: @Composable () -> Unit = {},
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
    /** Top-bar audio route button (headset picker), left of the language and settings buttons. */
    routeButton: @Composable () -> Unit = {},
    /** Top-bar full-access lock toggle, next to the route button. */
    accessButton: @Composable () -> Unit = {},
    /** Enabled languages and the current one; each tap moves auto → each language locked → auto. */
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
    /** Hands-free stage: the core big and centred, the cards out of the way. */
    stage: Boolean = false,
    /** Mic loudness 0..1 (read at draw time) and one-shot cues for the core. */
    level: () -> Float = { 0f },
    cues: kotlinx.coroutines.flow.Flow<com.pawnai.assistant.session.CoreCue>? = null,
    /** Gestures on the core; null = a plain tap toggles the session ([onMic]). */
    onCoreGesture: ((CoreGesture) -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) listState.animateScrollToItem(turns.size - 1) }
    val gesture: (CoreGesture) -> Unit = onCoreGesture ?: { if (it == CoreGesture.TAP) onMic(lang) }
    val topButtons: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            accessButton()
            routeButton()
            LanguageButton(languages, lang, locked, onLang)
            TextButton(onClick = onSettings, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)) {
                Text("⚙", color = Pawn.Cyan, fontSize = 24.sp)
            }
        }
    }
    val topControls: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.End) {
            topButtons()
            if (onHandsFree != null) HandsFreeSwitch(handsFree, onHandsFree)
        }
    }

    androidx.compose.animation.AnimatedContent(stage, label = "console-stage") { staged ->
    if (staged) StageLayout(
        turns, session, level, cues, gesture, topControls, timers, onTimerClick,
        deck = { if (onRecord != null || onAmbient != null) ControlDeck(onRecord, recording, onHistory, onPlaces, placesOn, ambientOn, onAmbient) },
    ) else
    Column(
        Modifier.fillMaxSize().background(Pawn.Void).scanlines(0.02f).padding(16.dp),
    ) {
        // Header: the title over the orb on the left (rings only, no crosshair below 120 dp); the top-bar
        // buttons on the right with the server ping (or the session status) and the hands-free switch under them.
        Row(verticalAlignment = Alignment.Top) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                NeonTitle("PAWN", 22.sp)
                PawnCore(Modifier.padding(top = 4.dp).size(108.dp), session, level, cues, gesture, sideSwipes = false)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                topButtons()
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (session == SessionState.Idle) diagnostics()
                        else Text(statusLine(session), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 12.sp)
                    }
                    if (onHandsFree != null) HandsFreeSwitch(handsFree, onHandsFree)
                }
            }
        }
        val live = when (session) {
            is SessionState.Listening -> session.partial
            is SessionState.Thinking -> session.text
            else -> ""
        }
        if (live.isNotEmpty()) Text("› $live", color = Pawn.Text, fontSize = 14.sp)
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
                items(turns, key = { it.atMillis }) { TurnCard(it, timers, onTimerClick) }
            }
        }
    }
    }
}

@Composable
private fun HandsFreeSwitch(handsFree: Boolean, onHandsFree: (Boolean) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
            fontFamily = PawnMono, fontSize = 10.sp,
        )
    }
}

/**
 * Hands-free stage: the core centred and large, status and the live transcript under it, the last
 * turn below, the control deck at the bottom. The status cards stay on the compact console
 * (swipe down on the core to go there).
 */
@Composable
private fun StageLayout(
    turns: List<TurnEntry>,
    session: SessionState,
    level: () -> Float,
    cues: kotlinx.coroutines.flow.Flow<com.pawnai.assistant.session.CoreCue>?,
    onGesture: (CoreGesture) -> Unit,
    topControls: @Composable () -> Unit,
    timers: com.pawnai.assistant.sdk.TimerService?,
    onTimerClick: ((String) -> Unit)?,
    deck: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Pawn.Void).scanlines(0.02f).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NeonTitle("PAWN", 22.sp, modifier = Modifier.weight(1f))
            topControls()
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight * 0.7f) * 0.88f
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PawnCore(Modifier.size(side), session, level, cues, onGesture, sideSwipes = false)
                Text(
                    statusLine(session), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
                val live = when (session) {
                    is SessionState.Listening -> session.partial
                    is SessionState.Thinking -> session.text
                    is SessionState.Speaking -> session.text
                    else -> ""
                }
                if (live.isNotEmpty()) Text(
                    live, color = if (session is SessionState.Speaking) Pawn.Speak else Pawn.Text, fontSize = 18.sp,
                    maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                else if (session == SessionState.Idle) Text(
                    CORE_HINT, color = Pawn.Muted.copy(alpha = 0.7f), fontFamily = PawnMono, fontSize = 10.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        if (timers != null) ActiveTimersBar(timers, onTimerClick = onTimerClick)
        val last = turns.lastOrNull()
        if (last != null && session == SessionState.Idle) {
            Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
                TurnCard(last, timers, onTimerClick)
            }
        }
        deck()
    }
}

/** What the core does, shown under it on the stage while idle. */
const val CORE_HINT = "tap talk · 2× tap repeat · hold hands-free / end\n↑ pawn deck · ↓ compact · ⇆ pages"

/**
 * Top-bar language switch: the current language's code, muted under auto-detect, outlined when locked.
 * Each tap moves auto → first language locked → next … → back to auto.
 */
@Composable
fun LanguageButton(languages: List<Lang>, lang: Lang, locked: Boolean, onLang: (Lang?) -> Unit) {
    val next: Lang? = cycleLang(languages, lang, locked)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onLang(next) }.padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Text(
            lang.code.uppercase(), color = if (locked) Pawn.Cyan else Pawn.Text,
            fontFamily = PawnMono, fontSize = 16.sp, letterSpacing = 1.sp,
        )
        Text(
            if (locked) "LOCK" else "AUTO", color = if (locked) Pawn.Cyan else Pawn.Muted,
            fontFamily = PawnMono, fontSize = 9.sp, letterSpacing = 1.sp,
        )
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
                fontFamily = PawnMono, fontSize = 11.sp, letterSpacing = 2.sp,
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
            .background(Pawn.Panel, HudSmallShape)
            .hudFrame(Pawn.CyanDim, arm = 8.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row {
            Text("›", color = Pawn.Cyan, fontFamily = PawnMono, fontSize = 14.sp)
            Spacer(Modifier.width(6.dp))
            Text(t.utterance, color = Pawn.Text, fontFamily = PawnMono, fontSize = 14.sp)
        }
        Text(
            (if (t.voice) "🎙 " else "") + "${t.route.name.lowercase()} · ${t.intentId ?: t.skillId ?: "—"} · ${t.millis} ms",
            color = Pawn.Muted, fontFamily = PawnMono, fontSize = 10.sp, modifier = Modifier.padding(start = 14.dp),
        )
        if (t.reply.isNotEmpty()) MarkdownLite(t.reply, Modifier.padding(top = 4.dp), color = Pawn.Speak)
        when (val c = t.card) {
            is Card.Countdown -> CountdownHud(c, timers, Modifier.padding(top = 6.dp), onTimerClick)
            is Card.Message -> MarkdownLite(
                c.body,
                Modifier.padding(top = 6.dp).fillMaxWidth()
                    .background(Pawn.Well, HudTinyShape)
                    .padding(8.dp),
            )
            null -> {}
        }
    }
}

