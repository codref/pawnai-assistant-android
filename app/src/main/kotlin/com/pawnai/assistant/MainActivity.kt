package com.pawnai.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import com.pawnai.assistant.ui.SessionStatusRow
import com.pawnai.assistant.ui.TimerDetailScreen
import com.pawnai.assistant.ui.settings.AudioSettingsScreen
import com.pawnai.assistant.ui.settings.HandsFreeSettingsScreen
import com.pawnai.assistant.ui.settings.Route
import com.pawnai.assistant.ui.settings.ServerSettingsScreen
import com.pawnai.assistant.ui.settings.SettingsHome
import com.pawnai.assistant.ui.settings.SettingsScaffold
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as PawnApp
    private lateinit var console: ConsoleController
    private var probeRunning by mutableStateOf(false)
    private var route by mutableStateOf(Route.CONSOLE)
    private var selectedTimerId by mutableStateOf<String?>(null)
    private var isAssistant by mutableStateOf(false)
    private var handsFree by mutableStateOf(false)
    private var serverStatus by mutableStateOf("")

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        console = ConsoleController(this, app.brain)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            PawnTheme {
                Column(Modifier.fillMaxSize().background(Pawn.Void).safeDrawingPadding()) {
                    BackHandler(enabled = route.parent != null) {
                        selectedTimerId = null
                        route = route.parent ?: Route.CONSOLE
                    }
                    if (route == Route.CONSOLE) Console()
                    else SettingsScaffold(
                        route.title,
                        onBack = {
                            selectedTimerId = null
                            route = route.parent ?: Route.CONSOLE
                        },
                    ) { SettingsPage(route) }
                }
            }
        }
        handleIntent(intent)
        // Follow hands-free changes made elsewhere (voice command, settings page) on the console switch.
        lifecycleScope.launch { com.pawnai.assistant.handsfree.HandsFree.on.collect { handsFree = it } }
    }

    @androidx.compose.runtime.Composable
    private fun Console() {
        val turns by app.brain.turns.collectAsState()
        val session by app.session.state.collectAsState()
        val llmReady = app.brain.llm?.ready?.collectAsState()?.value
        val langState by app.language.state.collectAsState()
        ConsoleScreen(
            turns, session,
            when (llmReady) { null -> null; true -> "gemma ready"; false -> "gemma idle" },
            isAssistant = isAssistant,
            onSetAssistant = ::openAssistantSettings,
            onSettings = { route = Route.SETTINGS },
            handsFree = handsFree,
            onHandsFree = ::toggleHandsFree,
            onMic = { lang -> toggleSession(lang) },
            statusRow = {
                SessionStatusRow(
                    app, handsFree,
                    onAudio = { route = Route.AUDIO },
                    onHandsFree = { route = Route.HANDS_FREE },
                    onServerSettings = { route = Route.SERVER },
                )
                com.pawnai.assistant.ui.RecordingBar(app)
                com.pawnai.assistant.ui.NowPlayingBar(app)
            },
            timers = app.timers,
            onTimerClick = ::openTimerDetail,
            languages = langState.allowed,
            lang = langState.current,
            locked = langState.mode != com.pawnai.assistant.sdk.LanguageControl.AUTO,
            onLang = { l -> app.language.setMode(l?.code ?: com.pawnai.assistant.sdk.LanguageControl.AUTO) },
        ) { text, lang -> lifecycleScope.launch { console.submit(text, lang) } }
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
            Route.HANDS_FREE -> HandsFreeSettingsScreen(handsFree, ::toggleHandsFree, isAssistant, ::openAssistantSettings)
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
}
