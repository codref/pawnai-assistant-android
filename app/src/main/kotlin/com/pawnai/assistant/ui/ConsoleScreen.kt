package com.pawnai.assistant.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.session.CoreCue
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.SettingsPage
import kotlinx.coroutines.flow.Flow

/** Everything the console shows. */
data class ConsoleState(
    val turns: List<TurnEntry>,
    val session: SessionState,
    /** Hands-free stage: the core big and centred, the cards out of the way. */
    val stage: Boolean,
    /** Pawn is the phone's assistant (long-press home / power). */
    val isAssistant: Boolean,
    val handsFree: Boolean,
    /** Enabled languages and the current one; [langLocked] = not on automatic. */
    val languages: List<Lang>,
    val lang: Lang,
    val langLocked: Boolean,
    val recording: Boolean,
    val ambient: Boolean,
    /** Location tracking is logging. */
    val places: Boolean,
)

/** Everything the console can ask for. */
interface ConsoleActions {
    fun open(dest: Dest)
    fun openPlayer()
    fun setAssistant()
    fun handsFree(on: Boolean)
    fun ambient(on: Boolean)
    /** Lock to [lang]; null = detect it. */
    fun language(lang: Lang?)
    /** Start a take, or show the one running. */
    fun record()
    fun core(gesture: CoreGesture, stage: Boolean)
}

/** The voice console: presence ring, controls, status cards and the shared turn history. Typing lives on the Pawn deck ([com.pawnai.assistant.ui.pawn.PawnDeck]). */
@Composable
fun ConsoleScreen(app: AppContainer, state: ConsoleState, on: ConsoleActions) {
    val (turns, session) = state
    val timers = app.timers
    val level = { app.session.level.value }
    val cues = app.session.cues
    val onTimer = { id: String -> on.open(Dest.Timer(id)) }
    val listState = rememberLazyListState()
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) listState.animateScrollToItem(turns.size - 1) }
    val gesture = { g: CoreGesture -> on.core(g, state.stage) }
    val topButtons: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AccessButton(app)
            RouteButton(app, onAudioSettings = { on.open(Dest.Setting(SettingsPage.AUDIO)) })
            LanguageButton(state.languages, state.lang, state.langLocked, on::language)
            TextButton(onClick = { on.open(Dest.Settings) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Text("⚙", color = Pawn.Cyan, fontSize = 24.sp)
            }
        }
    }
    val topControls: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.End) {
            topButtons()
            HandsFreeSwitch(state.handsFree, on::handsFree)
        }
    }

    AnimatedContent(state.stage, label = "console-stage") { staged ->
    if (staged) StageLayout(
        turns, session, level, cues, gesture, topControls, timers, onTimer,
        deck = { ControlDeck(state, on) },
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
                        if (session == SessionState.Idle) ServerStatusLine(app, onServerSettings = { on.open(Dest.Setting(SettingsPage.SERVER)) })
                        else Text(statusLine(session), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 12.sp)
                    }
                    HandsFreeSwitch(state.handsFree, on::handsFree)
                }
            }
        }
        val live = when (session) {
            is SessionState.Listening -> session.partial
            is SessionState.Thinking -> session.text
            else -> ""
        }
        if (live.isNotEmpty()) Text("› $live", color = Pawn.Text, fontSize = 14.sp)
        ControlDeck(state, on)
        // Status, recording and ambient cards scroll on their own. With no conversation yet they take all the
        // free space; once there are turns they are capped so the conversation stays visible.
        val maxStatus = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
        val statusSize = if (turns.isEmpty()) Modifier.weight(1f) else Modifier.heightIn(max = maxStatus)
        Column(Modifier.fillMaxWidth().then(statusSize).verticalScroll(rememberScrollState())) {
            RecordingCard(app, onTranscript = { on.open(Dest.Transcript(it)) })
            AmbientCard(app)
            SensorCard(app, onOpen = { on.open(Dest.Places) })
            NowPlayingBar(app, onOpen = on::openPlayer)
        }
        if (!state.isAssistant) {
            TextButton(onClick = on::setAssistant) {
                Text("Set Pawn as the phone's assistant (long-press home / power) ›", color = Pawn.Amber, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        ActiveTimersBar(timers, onTimerClick = onTimer)
        if (turns.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(turns, key = { it.atMillis }) { TurnCard(it, timers, onTimer) }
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
    cues: Flow<CoreCue>?,
    onGesture: (CoreGesture) -> Unit,
    topControls: @Composable () -> Unit,
    timers: TimerService?,
    onTimerClick: ((String) -> Unit)?,
    deck: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Pawn.Void).scanlines(0.02f).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NeonTitle("PAWN", 22.sp, modifier = Modifier.weight(1f))
            topControls()
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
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
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                else if (session == SessionState.Idle) Text(
                    CORE_HINT, color = Pawn.Muted.copy(alpha = 0.7f), fontFamily = PawnMono, fontSize = 10.sp,
                    textAlign = TextAlign.Center,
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
private fun ControlDeck(state: ConsoleState, on: ConsoleActions) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val blink = if (state.recording) rememberBlink().coerceAtLeast(0.55f) else 1f
        HudChip("● REC", Pawn.Rec.copy(alpha = blink), filled = state.recording, onClick = on::record)
        Spacer(Modifier.width(8.dp))
        HudChip("≡ TAKES", Pawn.Cyan, onClick = { on.open(Dest.Takes) })
        Spacer(Modifier.width(8.dp))
        // Always shown: muted while location tracking is off, filled while it logs.
        HudChip("◎ PLACES", if (state.places) Pawn.Cyan else Pawn.Muted, filled = state.places, onClick = { on.open(Dest.Places) })
        Spacer(Modifier.weight(1f))
        Text(
            "AMBIENT", color = if (state.ambient) Pawn.Cyan else Pawn.Muted,
            fontFamily = PawnMono, fontSize = 11.sp, letterSpacing = 2.sp,
        )
        Spacer(Modifier.width(6.dp))
        HudToggle(state.ambient, on::ambient, on = Pawn.Cyan)
    }
}

@Composable
fun TurnCard(
    t: TurnEntry,
    timers: TimerService? = null,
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

