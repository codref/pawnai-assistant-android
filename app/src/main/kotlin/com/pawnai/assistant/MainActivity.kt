package com.pawnai.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.pawnai.assistant.spike.EchoProbe
import com.pawnai.assistant.spike.SpikeLog
import com.pawnai.assistant.spike.SpikeScreen
import com.pawnai.assistant.spike.SttProbe
import com.pawnai.assistant.spike.SuspendingTts
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.ui.ConsoleScreen
import com.pawnai.assistant.ui.Pawn
import com.pawnai.assistant.ui.PawnTheme
import com.pawnai.assistant.ui.TimerDetailScreen
import com.pawnai.assistant.ui.settings.AudioSettingsScreen
import com.pawnai.assistant.ui.settings.HandsFreeSettingsScreen
import com.pawnai.assistant.ui.settings.Route
import com.pawnai.assistant.ui.settings.ServerSettingsScreen
import com.pawnai.assistant.ui.settings.SettingsHome
import com.pawnai.assistant.ui.settings.SettingsScaffold
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as PawnApp
    private lateinit var console: ConsoleController
    private var probeRunning by mutableStateOf(false)
    private var route by mutableStateOf(Route.CONSOLE)
    private var selectedTimerId by mutableStateOf<String?>(null)
    private var isAssistant by mutableStateOf(false)
    private var handsFree by mutableStateOf(false)
    /** Settings → Hands-free → "Centre the core". [stageOverride]: swiped down to compact (false) or to the stage (true); null = automatic. */
    private var stagePref by mutableStateOf(true)
    private var stageOverride by mutableStateOf<Boolean?>(null)
    private var serverStatus by mutableStateOf("")
    private var newTake by mutableStateOf(false)
    private var transcriptSession by mutableStateOf<String?>(null)
    /** Where back from a transcript goes: the Console, or the take history it was opened from. */
    private var transcriptFrom by mutableStateOf(Route.CONSOLE)
    private val consolePrefs by lazy { getSharedPreferences("console", MODE_PRIVATE) }
    /** Chat page: read typed replies out too (off = cards only). */
    private var speakReplies by mutableStateOf(false)
    /** The Pawn deck's picks, pins and notes: kept here so they outlive the page. */
    private val deck = com.pawnai.assistant.ui.pawn.DeckState()
    /** The deck's turns run on the activity's scope: swiping away must not cancel a reply on its way. */
    private val deckHost = object : com.pawnai.assistant.ui.pawn.DeckHost {
        override suspend fun submit(text: String, lang: com.pawnai.assistant.sdk.Lang) {
            lifecycleScope.async { console.submit(text, lang, speakReplies) }.await()
        }
        override suspend fun command(intent: String, slots: Map<String, Any>, shown: String, lang: com.pawnai.assistant.sdk.Lang): Boolean =
            lifecycleScope.async { console.command(intent, slots, shown, lang, speakReplies) }.await()
        override fun say(text: String, lang: com.pawnai.assistant.sdk.Lang) = console.say(text, lang)
    }
    /** Bumped by an intent asking for the Player page (the media notification's tap). */
    private var openPlayer by mutableStateOf(0)

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        console = ConsoleController(this, app.brain)
        speakReplies = consolePrefs.getBoolean(KEY_SPEAK_REPLIES, false)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            PawnTheme {
                // Player | Console (voice) | Chat (typed): kept across trips to Settings and back.
                val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = PAGE_CONSOLE) { 3 }
                androidx.compose.runtime.LaunchedEffect(openPlayer) {
                    if (openPlayer > 0) { route = Route.CONSOLE; pager.scrollToPage(PAGE_PLAYER) }
                }
                Column(Modifier.fillMaxSize().background(Pawn.Void).safeDrawingPadding()) {
                    BackHandler(enabled = route.parent != null) { back() }
                    // A quick cross-fade between the pages and Settings instead of a hard cut.
                    androidx.compose.animation.AnimatedContent(
                        route == Route.CONSOLE,
                        transitionSpec = {
                            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(140)) togetherWith
                                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(90))
                        },
                        label = "settings",
                    ) { onPages ->
                        if (onPages) ConsolePages(pager)
                        else SettingsScaffold(
                            route.title,
                            onBack = ::back,
                        ) { SettingsPage(route) }
                    }
                }
            }
        }
        handleIntent(intent)
        // Follow hands-free changes made elsewhere (voice command, settings page) on the console switch.
        lifecycleScope.launch { com.pawnai.assistant.handsfree.HandsFree.on.collect { handsFree = it; stageOverride = null } }
        stagePref = com.pawnai.assistant.handsfree.HandsFree.loadStage(this)
        lifecycleScope.launch { com.pawnai.assistant.handsfree.HandsFree.stage.collect { stagePref = it } }
    }

    /** The voice Console in the middle; swipe right for the Player, left for the Pawn deck over the same turns. */
    @androidx.compose.runtime.Composable
    private fun ConsolePages(pager: androidx.compose.foundation.pager.PagerState) {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val turns by app.brain.turns.collectAsState()
        val langState by app.language.state.collectAsState()
        val toConsole: () -> Unit = { scope.launch { pager.animateScrollToPage(PAGE_CONSOLE) } }
        val offConsole by androidx.compose.runtime.remember { androidx.compose.runtime.derivedStateOf { pager.currentPage != PAGE_CONSOLE } }
        BackHandler(enabled = offConsole) { toConsole() }
        // Neighbours stay composed (no first-frame build on a swipe); a short flick commits, and the snap is quick.
        val fling = androidx.compose.foundation.pager.PagerDefaults.flingBehavior(
            state = pager,
            snapPositionalThreshold = 0.2f,
            snapAnimationSpec = androidx.compose.animation.core.spring(
                stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                visibilityThreshold = 1f,
            ),
        )
        com.pawnai.assistant.ui.HudTabStrip(
            labels = listOf("player", "console", "pawn"),
            position = { pager.currentPage + pager.currentPageOffsetFraction },
            onSelect = { i -> scope.launch { pager.animateScrollToPage(i) } },
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        androidx.compose.foundation.pager.HorizontalPager(
            pager, Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            flingBehavior = fling,
            key = { it },
        ) { page ->
            // Only the settled page animates; the ones kept warm beside it hold still.
            val settled by androidx.compose.runtime.remember(page) {
                androidx.compose.runtime.derivedStateOf { pager.settledPage == page && !pager.isScrollInProgress }
            }
            androidx.compose.runtime.CompositionLocalProvider(com.pawnai.assistant.ui.LocalMotion provides (settled || page == pager.targetPage)) {
            if (page == PAGE_PLAYER) com.pawnai.assistant.ui.PlayerScreen(app, onBack = toConsole)
            else if (page == PAGE_CONSOLE) Console(
                onPlayer = { scope.launch { pager.animateScrollToPage(PAGE_PLAYER) } },
                onChat = { scope.launch { pager.animateScrollToPage(PAGE_CHAT) } },
            )
            else com.pawnai.assistant.ui.pawn.PawnDeck(
                app = app,
                deck = deck,
                host = deckHost,
                turns = turns,
                active = settled,
                lang = langState.current,
                speak = speakReplies,
                onSpeak = { on -> speakReplies = on; consolePrefs.edit().putBoolean(KEY_SPEAK_REPLIES, on).apply() },
                onBack = toConsole,
                onTimerClick = ::openTimerDetail,
            )
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Console(onPlayer: () -> Unit, onChat: () -> Unit) {
        val turns by app.brain.turns.collectAsState()
        val session by app.session.state.collectAsState()
        val stage = stageOverride ?: (stagePref && (handsFree || session != com.pawnai.assistant.session.SessionState.Idle))
        val langState by app.language.state.collectAsState()
        val recStatus by app.recorder.status.collectAsState()
        val ambientOn by app.ambient.on.collectAsState()
        val sensorPrefs by app.sensors.settings.collectAsState()
        if (newTake) com.pawnai.assistant.ui.NewTakeSheet(app, onDismiss = { newTake = false }, onStarted = { newTake = false })
        ConsoleScreen(
            turns, session,
            isAssistant = isAssistant,
            onSetAssistant = ::openAssistantSettings,
            onSettings = { route = Route.SETTINGS },
            handsFree = handsFree,
            onHandsFree = ::toggleHandsFree,
            onMic = { lang -> toggleSession(lang) },
            statusRow = {
                com.pawnai.assistant.ui.RecordingCard(app, onTranscript = ::openTranscript)
                com.pawnai.assistant.ui.AmbientCard(app)
                com.pawnai.assistant.ui.SensorCard(app, onOpen = { route = Route.INSIGHTS })
                com.pawnai.assistant.ui.NowPlayingBar(app, onOpen = onPlayer)
            },
            timers = app.timers,
            onTimerClick = ::openTimerDetail,
            diagnostics = { com.pawnai.assistant.ui.ServerStatusLine(app, onServerSettings = { route = Route.SERVER }) },
            routeButton = { com.pawnai.assistant.ui.RouteButton(app, onAudioSettings = { route = Route.AUDIO }) },
            accessButton = { com.pawnai.assistant.ui.AccessButton(app) },
            languages = langState.allowed,
            lang = langState.current,
            locked = langState.mode != com.pawnai.assistant.sdk.LanguageControl.AUTO,
            onLang = { l -> app.language.setMode(l?.code ?: com.pawnai.assistant.sdk.LanguageControl.AUTO) },
            onRecord = {
                when {
                    !recStatus.recording -> if (withMic()) newTake = true
                    recStatus.live -> openTranscript(recStatus.label)
                }
            },
            recording = recStatus.recording,
            onHistory = { route = Route.HISTORY },
            onPlaces = { route = Route.INSIGHTS },
            placesOn = sensorPrefs.enabled,
            ambientOn = ambientOn,
            onAmbient = ::toggleAmbient,
            stage = stage,
            level = { app.session.level.value },
            cues = app.session.cues,
            onCoreGesture = { g ->
                val a = com.pawnai.assistant.ui.coreAction(g, session, stage)
                if (!app.runCommonCoreAction(this, a, console::say)) when (a) {
                    com.pawnai.assistant.ui.CoreAction.START -> toggleSession(langState.current)
                    com.pawnai.assistant.ui.CoreAction.TOGGLE_HANDS_FREE -> toggleHandsFree(!handsFree)
                    com.pawnai.assistant.ui.CoreAction.OPEN_CHAT -> onChat()
                    com.pawnai.assistant.ui.CoreAction.COLLAPSE -> stageOverride = false
                    com.pawnai.assistant.ui.CoreAction.EXPAND -> stageOverride = true
                    else -> {}
                }
            },
        )
    }

    private fun openTranscript(session: String) {
        transcriptFrom = if (route == Route.HISTORY) Route.HISTORY else Route.CONSOLE
        transcriptSession = session
        route = Route.TRANSCRIPT
    }

    private fun back() {
        selectedTimerId = null
        route = if (route == Route.TRANSCRIPT) transcriptFrom else route.parent ?: Route.CONSOLE
    }

    /** True when the microphone may be used; otherwise asks for it. */
    private fun withMic(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        askMic.launch(Manifest.permission.RECORD_AUDIO)
        return false
    }

    private fun toggleAmbient(on: Boolean) {
        if (on && !withMic()) return
        lifecycleScope.launch {
            runCatching { app.ambient.setEnabled(on) }
                .onFailure { android.widget.Toast.makeText(this@MainActivity, "Ambient: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    private fun openTimerDetail(id: String) {
        selectedTimerId = id
        route = Route.TIMER_DETAIL
    }

    @androidx.compose.runtime.Composable
    private fun SettingsPage(r: Route) {
        when (r) {
            Route.CONSOLE -> {}
            Route.TIMER_DETAIL -> {
                val id = selectedTimerId
                if (id == null) {
                    route = Route.CONSOLE
                } else {
                    TimerDetailScreen(
                        timerId = id,
                        timers = app.timers,
                        onGone = {
                            selectedTimerId = null
                            route = Route.CONSOLE
                        },
                    )
                }
            }
            Route.TRANSCRIPT -> transcriptSession?.let { com.pawnai.assistant.ui.TranscriptScreen(app, it) } ?: run { route = Route.CONSOLE }
            Route.HISTORY -> com.pawnai.assistant.ui.TakeHistoryScreen(app, onTranscript = ::openTranscript)
            Route.SETTINGS -> SettingsHome(app, handsFree, isAssistant, appVersion) { route = it }
            Route.SERVER -> ServerSettingsScreen(
                url = app.brain.server.url, hasToken = app.brain.server.hasToken, status = serverStatus,
                onSave = { u, t ->
                    app.brain.server.save(u, t); serverStatus = "saved"
                    lifecycleScope.launch { app.serverHealth.check() }
                },
                onTest = ::testServer,
            )
            Route.PHONE_BRIDGE -> com.pawnai.assistant.ui.settings.PhoneBridgeSettingsScreen(app)
            Route.VOICE -> com.pawnai.assistant.voice.VoiceSetupScreen(app)
            Route.LANGUAGE -> com.pawnai.assistant.ui.settings.LanguageSettingsScreen(app)
            Route.BRAIN -> com.pawnai.assistant.ui.settings.BrainSetupScreen(app)
            Route.AUDIO -> AudioSettingsScreen(app)
            Route.PLAYBACK -> com.pawnai.assistant.ui.settings.PlaybackSettingsScreen(app)
            Route.RECORDING -> com.pawnai.assistant.ui.settings.RecordingSettingsScreen(app)
            Route.AMBIENT -> com.pawnai.assistant.ui.settings.AmbientSettingsScreen(app)
            Route.SENSORS -> com.pawnai.assistant.ui.settings.SensorSettingsScreen(app)
            Route.INSIGHTS -> com.pawnai.assistant.ui.insights.InsightsScreen(app, onSettings = { route = Route.SENSORS })
            Route.HANDS_FREE -> HandsFreeSettingsScreen(
                handsFree, ::toggleHandsFree, isAssistant, ::openAssistantSettings,
                stage = stagePref, onStage = { com.pawnai.assistant.handsfree.HandsFree.setStage(this, it); stageOverride = null },
            )
            Route.DIAGNOSTICS -> SpikeScreen(probeRunning, ::runProbe) { com.pawnai.assistant.ui.AudioTestPanel(app) }
        }
    }

    private val appVersion: String
        get() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()

    override fun onResume() {
        super.onResume()
        isAssistant = getSystemService(android.app.role.RoleManager::class.java)
            .isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT)
        handsFree = com.pawnai.assistant.handsfree.HandsFree.enabled(this)
        // A mic foreground service can only (re)start from the foreground: do it whenever the app is opened.
        if (handsFree && !com.pawnai.assistant.handsfree.WakeService.running &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) com.pawnai.assistant.handsfree.HandsFree.start(this)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) app.ambient.resumeIfEnabled()
        app.sensors.resumeIfEnabled()
        // Warm Gemma while the user is looking at the app, so the first LLM turn is not a cold start.
        app.brain.llm?.prewarm()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** `adb shell am start -n com.pawnai.assistant/.MainActivity --es probe all` */
    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra("probe")?.let { route = Route.DIAGNOSTICS; runProbe(it) }
        // adb provisioning of the server URL (the token is typed in Settings › Pawn server)
        intent?.getStringExtra("server_url")?.let { app.brain.server.save(it, null); route = Route.SERVER }
        if (intent?.getBooleanExtra("talk", false) == true) toggleSession(app.language.prior())
        // From the Ambient tile when Android refused the microphone service from the background.
        if (intent?.getBooleanExtra(EXTRA_AMBIENT_ON, false) == true) { intent.removeExtra(EXTRA_AMBIENT_ON); toggleAmbient(true) }
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true) { intent.removeExtra(EXTRA_OPEN_PLAYER); openPlayer++ }
        intent?.getStringExtra(AndroidTimerService.EXTRA_ID)?.takeIf { it.isNotBlank() }?.let { openTimerDetail(it) }
    }

    private fun runProbe(which: String) {
        if (which == "battery" || which == "battery-stop") {
            val i = Intent(this, com.pawnai.assistant.spike.WakeBatteryService::class.java)
            if (which == "battery-stop") i.action = com.pawnai.assistant.spike.WakeBatteryService.ACTION_STOP
            i.putExtra("minutes", intent?.getIntExtra("minutes", 60) ?: 60)
            i.putExtra("phase", intent?.getIntExtra("phase", 4) ?: 4)
            startForegroundService(i)
            return
        }
        if (probeRunning) return
        probeRunning = true
        lifecycleScope.launch {
            val tts = runCatching { SuspendingTts.create(this@MainActivity) }.getOrElse {
                SpikeLog.i("TTS init failed: ${it.message}"); probeRunning = false; return@launch
            }
            try {
                if (which == "stt" || which == "all") runCatching { SttProbe(this@MainActivity).run(tts) }
                    .onFailure { SpikeLog.i("STT probe crashed: $it") }
                if (which == "vadfile") runCatching { com.pawnai.assistant.spike.VadFileProbe(this@MainActivity).run() }
                    .onFailure { SpikeLog.i("VAD file probe crashed: $it") }
                if (which == "llm") runCatching { com.pawnai.assistant.spike.LlmProbe(this@MainActivity, intent?.getStringExtra("model"), intent?.getStringExtra("backend")).run() }
                    .onFailure { SpikeLog.i("LLM probe crashed: $it") }
                if (which == "wakefile") runCatching { com.pawnai.assistant.spike.WakeFileProbe(this@MainActivity).run() }
                    .onFailure { SpikeLog.i("Wake file probe crashed: $it") }
                if (which == "bargein") runCatching { com.pawnai.assistant.spike.BargeInProbe(this@MainActivity).run(tts) }
                    .onFailure { SpikeLog.i("Barge-in probe crashed: $it") }
                if (which == "echo" || which == "all") runCatching { EchoProbe(this@MainActivity).run(tts) }
                    .onFailure { SpikeLog.i("Echo probe crashed: $it") }
                SpikeLog.i("== done ==")
            } finally {
                tts.shutdown()
                probeRunning = false
            }
        }
    }

    /** The assistant role cannot be requested with a dialog: send the user to the default-apps screen. */
    private fun openAssistantSettings() {
        val intents = listOf(
            Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        )
        intents.firstOrNull { it.resolveActivity(packageManager) != null }?.let { startActivity(it) }
    }

    /** One real conversation turn: proves URL, token and the agent all work. */
    private fun testServer() {
        val s = app.brain.server
        if (!s.configured) { serverStatus = "no URL"; return }
        serverStatus = "testing…"
        lifecycleScope.launch {
            val t0 = System.nanoTime()
            serverStatus = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.pawnai.assistant.skills.pawn.PawnServerClient(s.url, s.token, 30_000)
                        .voice("voice:android-test", "Rispondi solo: ok", lang = "it")
                }
            }.fold(
                { "OK in ${(System.nanoTime() - t0) / 1_000_000} ms: \"${it.text.take(80)}\"" },
                { "failed: ${it.message}" },
            )
        }
    }

    private fun toggleHandsFree(on: Boolean) {
        if (on && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        com.pawnai.assistant.handsfree.HandsFree.set(this, on)
        handsFree = on
    }

    private fun toggleSession(lang: com.pawnai.assistant.sdk.Lang) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        if (app.session.running) com.pawnai.assistant.session.AssistantService.stop(this, "console ring tap")
        else com.pawnai.assistant.session.AssistantService.start(this, lang)
    }

    override fun onDestroy() {
        console.close()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_AMBIENT_ON = "ambient_on"
        const val EXTRA_OPEN_PLAYER = "open_player"
        private const val KEY_SPEAK_REPLIES = "speak_replies"
        private const val PAGE_PLAYER = 0
        private const val PAGE_CONSOLE = 1
        private const val PAGE_CHAT = 2
    }
}
