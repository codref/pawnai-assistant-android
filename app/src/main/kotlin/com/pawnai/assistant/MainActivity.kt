package com.pawnai.assistant

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.pawnai.assistant.alerts.AlertNotifications
import com.pawnai.assistant.handsfree.HandsFree
import com.pawnai.assistant.handsfree.WakeService
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.AssistantService
import com.pawnai.assistant.ui.MainActions
import com.pawnai.assistant.ui.MainScreen
import com.pawnai.assistant.ui.hud.PawnTheme
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.SettingsPage
import kotlinx.coroutines.launch

/** The app's window. What only an activity can do (permissions, intents) is here; the rest is [MainModel]. */
class MainActivity : ComponentActivity(), MainActions {
    private val model: MainModel by viewModels()
    private val app get() = model.app

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!granted(Manifest.permission.RECORD_AUDIO)) ask.launch(Manifest.permission.RECORD_AUDIO)
        else if (!granted(Manifest.permission.POST_NOTIFICATIONS)) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { PawnTheme { MainScreen(model, this) } }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        app.playback.watch(true)
        app.alerts.syncSoon(minAgeMs = 60_000)
    }

    override fun onStop() {
        app.playback.watch(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        model.isAssistant = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
        val mic = granted(Manifest.permission.RECORD_AUDIO)
        // A mic foreground service can only (re)start from the foreground: do it whenever the app is opened.
        if (HandsFree.enabled(this) && !WakeService.running && mic) HandsFree.start(this)
        if (mic) app.ambient.resumeIfEnabled()
        app.sensors.resumeIfEnabled()
        // Warm Gemma while the user is looking at the app, so the first LLM turn is not a cold start.
        app.brain.llm?.prewarm()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // Debug builds only: `adb shell am start -n com.pawnai.assistant/.MainActivity --es probe all`
        intent.getStringExtra("probe")?.let { model.nav.open(Dest.Setting(SettingsPage.DIAGNOSTICS)); Probes.run(this, it, intent) }
        // adb provisioning of the server URL (the token is typed in Settings › Pawn server)
        intent.getStringExtra("server_url")?.let { model.saveServer(it, null); model.nav.open(Dest.Setting(SettingsPage.SERVER)) }
        if (intent.getBooleanExtra("talk", false)) toggleSession(app.language.prior())
        // From the Ambient tile when Android refused the microphone service from the background.
        if (intent.getBooleanExtra(EXTRA_AMBIENT_ON, false)) toggleAmbient(true)
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) model.openPlayer++
        if (intent.getBooleanExtra(AlertNotifications.EXTRA_REMINDERS, false)) model.nav.open(Dest.Reminders)
        intent.getStringExtra(AlertNotifications.EXTRA_RECORD)?.let { key ->
            intent.removeExtra(AlertNotifications.EXTRA_RECORD)
            model.nav.home()
            if (withMic()) lifecycleScope.launch { app.alerts.record(key) }
        }
        intent.getStringExtra(AndroidTimerService.EXTRA_ID)?.takeIf { it.isNotBlank() }?.let { model.nav.open(Dest.Timer(it)) }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** True when the microphone may be used; otherwise asks for it. */
    override fun withMic(): Boolean {
        if (granted(Manifest.permission.RECORD_AUDIO)) return true
        ask.launch(Manifest.permission.RECORD_AUDIO)
        return false
    }

    override fun toggleAmbient(on: Boolean) {
        if (on && !withMic()) return
        lifecycleScope.launch {
            runCatching { app.ambient.setEnabled(on) }
                .onFailure { Toast.makeText(this@MainActivity, "Ambient: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    override fun toggleHandsFree(on: Boolean) {
        if (on && !withMic()) return
        HandsFree.set(this, on)
    }

    override fun toggleSession(lang: Lang) {
        if (!withMic()) return
        if (app.session.running) AssistantService.stop(this, "console ring tap") else AssistantService.start(this, lang)
    }

    /** The assistant role cannot be requested with a dialog: send the user to the default-apps screen. */
    override fun openAssistantSettings() {
        listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
            .map(::Intent).firstOrNull { it.resolveActivity(packageManager) != null }?.let(::startActivity)
    }

    companion object {
        const val EXTRA_AMBIENT_ON = "ambient_on"
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
