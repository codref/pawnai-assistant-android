package com.pawnai.assistant.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.session.CoreCue
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.alerts.CallCards
import com.pawnai.assistant.ui.alerts.DueReminders
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChip
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudSmallShape
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudTinyShape
import com.pawnai.assistant.ui.hud.HudToggle
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.NeonTitle
import com.pawnai.assistant.ui.hud.SectionHeader
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.hudFrame
import com.pawnai.assistant.ui.hud.rememberBlink
import com.pawnai.assistant.ui.hud.scanlines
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
    /** Open reminders. */
    val reminders: Int,
    val recording: Boolean,
    val ambient: Boolean,
    /** Location tracking is logging. */
    val places: Boolean,
)

/** Everything the console can ask for. */
interface ConsoleActions {
    fun open(dest: Dest)
    fun setAssistant()
    fun handsFree(on: Boolean)
    fun ambient(on: Boolean)
    /** Lock to [lang]; null = detect it. */
    fun language(lang: Lang?)
    /** Start a take, or show the one running. */
    fun record()
    fun core(gesture: CoreGesture, stage: Boolean)
    /** Send [text] as if it were typed. */
    fun ask(text: String)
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
            HudIconButton(HudIcons.Settings, "Settings", size = 24.dp) { on.open(Dest.Settings) }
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
                NeonTitle("PAWN", style = HudType.display)
                PawnCore(Modifier.padding(top = 4.dp).size(108.dp), session, level, cues, gesture, sideSwipes = false)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                topButtons()
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (session == SessionState.Idle) ServerStatusLine(app, onServerSettings = { on.open(Dest.Setting(SettingsPage.SERVER)) })
                        else HudText(statusLine(session), color = Pawn.Muted, style = HudType.small)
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
        if (live.isNotEmpty()) HudText("> $live", style = HudType.lead)
        ControlDeck(state, on)
        // Status, recording and ambient cards scroll on their own. With no conversation yet they take all the
        // free space; once there are turns they are capped so the conversation stays visible.
        val maxStatus = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
        val statusSize = if (turns.isEmpty()) Modifier.weight(1f) else Modifier.heightIn(max = maxStatus)
        Column(Modifier.fillMaxWidth().then(statusSize).verticalScroll(rememberScrollState())) {
            CallCards(app)
            DueReminders(app, onAll = { on.open(Dest.Reminders) })
            RecordingCard(app, onTranscript = { on.open(Dest.Transcript(it)) })
            AmbientCard(app)
            SensorCard(app, onOpen = { on.open(Dest.Places) })
            if (turns.isEmpty() && session == SessionState.Idle && !state.recording) TryAsking(state.lang, on::ask)
        }
        if (!state.isAssistant) {
            HudButton("Set Pawn as the phone's assistant (long-press home / power)", color = Pawn.Amber, quiet = true, onClick = on::setAssistant)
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
        HudToggle(checked = handsFree, onChange = onHandsFree)
        HudText("hands-free", color = if (handsFree) Pawn.Speak else Pawn.Muted, style = HudType.micro)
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
            NeonTitle("PAWN", modifier = Modifier.weight(1f), style = HudType.display)
            topControls()
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight * 0.7f) * 0.88f
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PawnCore(Modifier.size(side), session, level, cues, onGesture, sideSwipes = false)
                HudText(statusLine(session), color = Pawn.Muted, modifier = Modifier.padding(top = 4.dp))
                val live = when (session) {
                    is SessionState.Listening -> session.partial
                    is SessionState.Thinking -> session.text
                    is SessionState.Speaking -> session.text
                    else -> ""
                }
                if (live.isNotEmpty()) HudText(live, color = if (session is SessionState.Speaking) Pawn.Speak else Pawn.Text, maxLines = 4, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = HudType.lead)
                else if (session == SessionState.Idle) HudText(CORE_HINT, color = Pawn.Muted.copy(alpha = 0.7f), textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = HudType.micro)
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
        HudText(lang.code.uppercase(), color = if (locked) Pawn.Cyan else Pawn.Text, style = HudType.lead)
        HudText(if (locked) "LOCK" else "AUTO", color = if (locked) Pawn.Cyan else Pawn.Muted, style = HudType.micro)
    }
}

/** Record, takes, places, ambient: always one tap away. Lit = running now. */
@Composable
private fun ControlDeck(state: ConsoleState, on: ConsoleActions) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = Space.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        val blink = if (state.recording) rememberBlink().coerceAtLeast(0.55f) else 1f
        HudChip("REC", Pawn.Rec.copy(alpha = blink), filled = state.recording, icon = HudIcons.Record, onClick = on::record)
        HudChip(if (state.reminders > 0) "REMINDERS ${state.reminders}" else "REMINDERS", if (state.reminders > 0) Pawn.Amber else Pawn.Muted, icon = HudIcons.Bell) { on.open(Dest.Reminders) }
        HudChip("AMBIENT", if (state.ambient) Pawn.Cyan else Pawn.Muted, filled = state.ambient, icon = HudIcons.Wave) { on.ambient(!state.ambient) }
        HudChip("PLACES", if (state.places) Pawn.Cyan else Pawn.Muted, filled = state.places, icon = HudIcons.Place) { on.open(Dest.Places) }
        HudChip("TAKES", Pawn.Cyan, icon = HudIcons.Rows) { on.open(Dest.Takes) }
    }
}

/** An idle console says what it can do; a tap asks it. */
@Composable
private fun TryAsking(lang: Lang, onAsk: (String) -> Unit) = Column(Modifier.padding(top = Space.l)) {
    SectionHeader("try")
    (if (lang.canonical == Lang.IT) TRY_IT else TRY_EN).forEach { line ->
        Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).clickable(role = Role.Button) { onAsk(line) }, verticalAlignment = Alignment.CenterVertically) {
            HudIcon(HudIcons.Chevron, null, tint = Pawn.CyanDim, size = 12.dp)
            Spacer(Modifier.width(Space.s))
            HudText(line, color = Pawn.Muted)
        }
    }
}

private val TRY_IT = listOf("Che riunioni ho oggi?", "Metti la mia musica", "Ti racconto una cosa", "Che cosa sai fare?")
private val TRY_EN = listOf("What meetings do I have today?", "Play my music", "Let me tell you something", "What can you do?")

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
        if (t.utterance.isNotEmpty()) Row { // empty: Pawn spoke first ("È tutto?")
            HudIcon(HudIcons.Chevron, null, Modifier.padding(top = 3.dp), size = 14.dp)
            Spacer(Modifier.width(6.dp))
            HudText(t.utterance)
        }
        TurnMeta(t)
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


/** Under what was said: how it was asked and who answered, in how long. */
@Composable
fun TurnMeta(t: TurnEntry, modifier: Modifier = Modifier) = Row(modifier.padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
    if (t.voice) { HudIcon(HudIcons.Mic, "by voice", tint = Pawn.Muted, size = 11.dp); Spacer(Modifier.width(4.dp)) }
    HudText("${t.route.name.lowercase()} · ${t.intentId ?: t.skillId ?: "—"} · ${t.millis} ms", color = Pawn.Muted, style = HudType.micro, maxLines = 1)
}
