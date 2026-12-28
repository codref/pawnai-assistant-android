package com.pawnai.assistant.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.MainModel
import com.pawnai.assistant.Probes
import com.pawnai.assistant.handsfree.HandsFree
import com.pawnai.assistant.runCommonCoreAction
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.alerts.RemindersScreen
import com.pawnai.assistant.ui.hud.HudScreen
import com.pawnai.assistant.ui.hud.HudTabStrip
import com.pawnai.assistant.ui.hud.LocalMotion
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.insights.InsightsScreen
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.NavHost
import com.pawnai.assistant.ui.nav.SettingsPage
import com.pawnai.assistant.ui.pawn.PawnDeck
import com.pawnai.assistant.ui.player.HistoryPage
import com.pawnai.assistant.ui.player.ListMenu
import com.pawnai.assistant.ui.player.ListPage
import com.pawnai.assistant.ui.player.MiniPlayer
import com.pawnai.assistant.ui.player.NowPlaying
import com.pawnai.assistant.ui.player.PlayerPage
import com.pawnai.assistant.ui.player.SearchPage
import com.pawnai.assistant.ui.settings.AmbientSettingsScreen
import com.pawnai.assistant.ui.settings.AudioSettingsScreen
import com.pawnai.assistant.ui.settings.BrainSetupScreen
import com.pawnai.assistant.ui.settings.HandsFreeSettingsScreen
import com.pawnai.assistant.ui.settings.LanguageSettingsScreen
import com.pawnai.assistant.ui.settings.PhoneBridgeSettingsScreen
import com.pawnai.assistant.ui.settings.PlaybackSettingsScreen
import com.pawnai.assistant.ui.settings.RecordingSettingsScreen
import com.pawnai.assistant.ui.settings.SensorSettingsScreen
import com.pawnai.assistant.ui.settings.ServerSettingsScreen
import com.pawnai.assistant.ui.settings.SettingsHome
import com.pawnai.assistant.voice.VoiceSetupScreen
import kotlinx.coroutines.launch

/** What the screens ask of the activity. */
interface MainActions {
    /** True when the microphone may be used; otherwise asks for it. */
    fun withMic(): Boolean
    fun toggleSession(lang: Lang)
    fun toggleHandsFree(on: Boolean)
    fun toggleAmbient(on: Boolean)
    fun openAssistantSettings()
}

private const val PAGE_PLAYER = 0
private const val PAGE_CONSOLE = 1
private const val PAGE_DECK = 2

/** The whole app: the Player | Console | Pawn pager, and every page opened from it. */
@Composable
fun MainScreen(model: MainModel, actions: MainActions) {
    val nav = model.nav
    val pager = rememberPagerState(initialPage = PAGE_CONSOLE) { 3 }
    LaunchedEffect(model.openPlayer) {
        if (model.openPlayer > 0) { nav.home(); pager.scrollToPage(PAGE_PLAYER); model.nowPlaying = !model.app.playback.deck.value.empty }
    }
    val mini = @Composable { MiniPlayer(model.player, onOpen = { model.nowPlaying = true }) }
    Box(Modifier.fillMaxSize().background(Pawn.Void)) {
        NavHost(nav, Modifier.fillMaxSize().safeDrawingPadding()) { dest ->
            if (dest == Dest.Home) HomePages(model, actions, pager, mini)
            else Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    HudScreen(dest.title, onBack = nav::back, actions = { if (dest is Dest.Music) ListMenu(model.player, dest.source, nav) }) { Page(dest, model, actions) }
                }
                mini()
            }
        }
        NowPlaying(model.player, model.nowPlaying, nav, onClose = { model.nowPlaying = false })
    }
}

/** The voice Console in the middle; swipe right for the Player, left for the Pawn deck over the same turns. */
@Composable
private fun HomePages(model: MainModel, actions: MainActions, pager: PagerState, mini: @Composable () -> Unit) = Column(Modifier.fillMaxSize()) {
    val app = model.app
    val scope = rememberCoroutineScope()
    val turns by app.brain.turns.collectAsState()
    val language by app.language.state.collectAsState()
    fun go(page: Int) { scope.launch { pager.animateScrollToPage(page) } }
    val offConsole by remember { derivedStateOf { pager.currentPage != PAGE_CONSOLE } }
    BackHandler(enabled = offConsole && !model.nav.canGoBack) { go(PAGE_CONSOLE) }
    HudTabStrip(
        labels = listOf("player", "console", "pawn"),
        position = { pager.currentPage + pager.currentPageOffsetFraction },
        onSelect = ::go,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
    // Neighbours stay composed (no first-frame build on a swipe); a short flick commits, and the snap is quick.
    HorizontalPager(
        pager, Modifier.fillMaxSize(),
        beyondViewportPageCount = 1,
        flingBehavior = PagerDefaults.flingBehavior(
            state = pager,
            snapPositionalThreshold = 0.2f,
            snapAnimationSpec = spring(stiffness = Spring.StiffnessMedium, visibilityThreshold = 1f),
        ),
        key = { it },
    ) { page ->
        // Only the settled page animates; the ones kept warm beside it hold still.
        val settled by remember(page) { derivedStateOf { pager.settledPage == page && !pager.isScrollInProgress } }
        CompositionLocalProvider(LocalMotion provides (LocalMotion.current && (settled || page == pager.targetPage))) {
            when (page) {
                PAGE_PLAYER -> Column {
                    PlayerPage(model.player, model.nav, active = settled, modifier = Modifier.weight(1f))
                    mini()
                }
                PAGE_CONSOLE -> Column {
                    Box(Modifier.weight(1f)) { Console(model, actions, onDeck = { go(PAGE_DECK) }) }
                    mini()
                }
                else -> PawnDeck(
                    app = app, deck = model.deck, host = model.deckHost, turns = turns, active = settled,
                    lang = language.current,
                    speak = model.speakReplies, onSpeak = model::speakReplies,
                    onBack = { go(PAGE_CONSOLE) },
                    onTimerClick = { model.nav.open(Dest.Timer(it)) },
                    abovePrompt = mini,
                )
            }
        }
    }
}

@Composable
private fun Console(model: MainModel, actions: MainActions, onDeck: () -> Unit) {
    val app = model.app
    val nav = model.nav
    val context = LocalContext.current
    val turns by app.brain.turns.collectAsState()
    val session by app.session.state.collectAsState()
    val handsFree by HandsFree.on.collectAsState()
    val stagePref by HandsFree.stage.collectAsState()
    val language by app.language.state.collectAsState()
    val recorder by app.recorder.status.collectAsState()
    val ambient by app.ambient.on.collectAsState()
    val sensors by app.sensors.settings.collectAsState()
    val alerts by app.alerts.book.collectAsState()
    val stage = model.stageOverride ?: (stagePref && (handsFree || session != SessionState.Idle))
    if (model.newTake) NewTakeSheet(app, onDismiss = { model.newTake = false }, onStarted = { model.newTake = false })

    val state = ConsoleState(
        turns = turns, session = session, stage = stage,
        isAssistant = model.isAssistant, handsFree = handsFree,
        languages = language.allowed, lang = language.current, langLocked = language.mode != LanguageControl.AUTO,
        reminders = alerts.reminders.size,
        recording = recorder.recording, ambient = ambient, places = sensors.enabled,
    )
    val on = remember(model, actions) {
        object : ConsoleActions {
            override fun open(dest: Dest) = nav.open(dest)
            override fun setAssistant() = actions.openAssistantSettings()
            override fun handsFree(on: Boolean) = actions.toggleHandsFree(on)
            override fun ambient(on: Boolean) = actions.toggleAmbient(on)
            override fun language(lang: Lang?) { app.language.setMode(lang?.code ?: LanguageControl.AUTO) }
            override fun record() {
                val rec = app.recorder.status.value
                when {
                    !rec.recording -> if (actions.withMic()) model.newTake = true
                    rec.live -> nav.open(Dest.Transcript(rec.label))
                }
            }
            override fun ask(text: String) = model.ask(text)
            override fun core(gesture: CoreGesture, stage: Boolean) {
                val action = coreAction(gesture, app.session.state.value, stage)
                if (app.runCommonCoreAction(context, action, model.console::say)) return
                when (action) {
                    CoreAction.START -> actions.toggleSession(app.language.state.value.current)
                    CoreAction.TOGGLE_HANDS_FREE -> actions.toggleHandsFree(!HandsFree.on.value)
                    CoreAction.OPEN_CHAT -> onDeck()
                    CoreAction.COLLAPSE -> model.stageOverride = false
                    CoreAction.EXPAND -> model.stageOverride = true
                    else -> {}
                }
            }
        }
    }
    ConsoleScreen(app, state, on)
}

/** Every page behind the home pager. */
@Composable
private fun Page(dest: Dest, model: MainModel, actions: MainActions) {
    val app = model.app
    val nav = model.nav
    when (dest) {
        Dest.Home -> {}
        is Dest.Timer -> TimerDetailScreen(timerId = dest.id, timers = app.timers, onGone = nav::home)
        is Dest.Transcript -> TranscriptScreen(app, dest.session)
        Dest.Takes -> TakeHistoryScreen(app, onTranscript = { nav.open(Dest.Transcript(it)) })
        Dest.Reminders -> RemindersScreen(app, onBridge = { nav.open(Dest.Setting(SettingsPage.PHONE_BRIDGE)) }, onShown = nav::home)
        Dest.Places -> InsightsScreen(app, onSettings = { nav.open(Dest.Setting(SettingsPage.SENSORS)) })
        is Dest.Music -> ListPage(model.player, dest.source, nav)
        Dest.Search -> SearchPage(model.player, nav)
        Dest.History -> HistoryPage(model.player)
        Dest.Settings -> SettingsHome(app, model.isAssistant) { nav.open(Dest.Setting(it)) }
        is Dest.Setting -> Settings(dest.page, model, actions)
    }
}

@Composable
private fun Settings(page: SettingsPage, model: MainModel, actions: MainActions) {
    val app = model.app
    val context = LocalContext.current
    when (page) {
        SettingsPage.SERVER -> ServerSettingsScreen(
            url = app.server.url, hasToken = app.server.hasToken, status = model.serverTest,
            onSave = model::saveServer, onTest = model::testServer,
        )
        SettingsPage.PHONE_BRIDGE -> PhoneBridgeSettingsScreen(app)
        SettingsPage.VOICE -> VoiceSetupScreen(app)
        SettingsPage.LANGUAGE -> LanguageSettingsScreen(app)
        SettingsPage.BRAIN -> BrainSetupScreen(app)
        SettingsPage.AUDIO -> AudioSettingsScreen(app)
        SettingsPage.PLAYBACK -> PlaybackSettingsScreen(app)
        SettingsPage.RECORDING -> RecordingSettingsScreen(app)
        SettingsPage.AMBIENT -> AmbientSettingsScreen(app)
        SettingsPage.SENSORS -> SensorSettingsScreen(app)
        SettingsPage.HANDS_FREE -> {
            val handsFree by HandsFree.on.collectAsState()
            val stage by HandsFree.stage.collectAsState()
            HandsFreeSettingsScreen(
                handsFree, actions::toggleHandsFree, model.isAssistant, actions::openAssistantSettings,
                stage = stage, onStage = { HandsFree.setStage(context, it); model.stageOverride = null },
            )
        }
        SettingsPage.DIAGNOSTICS -> Probes.Screen { AudioTestPanel(app) }
    }
}
