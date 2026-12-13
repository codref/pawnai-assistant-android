package com.pawnai.assistant.assist

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.runCommonCoreAction
import com.pawnai.assistant.access.AccessState
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.AssistantService
import com.pawnai.assistant.session.SessionState
import com.pawnai.assistant.ui.OverlayScreen
import com.pawnai.assistant.ui.PawnTheme
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The assistant overlay: shown over any app (and the lock screen) by the assist gesture. It starts
 * the same Speaker-mode voice session as the tile/ring and closes itself when the session ends.
 */
class PawnInteractionSession(context: Context) : VoiceInteractionSession(context), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    private val app get() = context.applicationContext as PawnApp
    private var startedAt = 0L
    @Volatile private var touchedAt = 0L

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        // The overlay window sits above every activity, so it would cover the unlock prompt and the
        // PIN screen: step aside (invisible, touches pass through) while an unlock is pending.
        lifecycleScope.launch { app.access.state.collect { veil(it is AccessState.Pending) } }
    }

    private fun veil(on: Boolean) {
        val w = window.window ?: return
        val pass = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (on) w.addFlags(pass) else w.clearFlags(pass)
        w.attributes = w.attributes.apply { alpha = if (on) 0f else 1f }
    }

    override fun onCreateContentView(): View {
        window.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        return ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@PawnInteractionSession)
            setViewTreeSavedStateRegistryOwner(this@PawnInteractionSession)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                PawnTheme {
                    val state by app.session.state.collectAsState()
                    val turns by app.brain.turns.collectAsState()
                    OverlayScreen(
                        state = state,
                        turns = turns.filter { it.voice && it.atMillis >= startedAt },
                        onDismiss = { hide() },
                        onRing = { if (app.session.running) AssistantService.stop(context, "overlay ring tap") else startVoice() },
                        timers = app.timers,
                        onTimerClick = { id -> openTimerDetail(id) },
                        onActivity = { touchedAt = System.currentTimeMillis() },
                        level = { app.session.level.value },
                        cues = app.session.cues,
                        onCoreGesture = { g ->
                            touchedAt = System.currentTimeMillis()
                            val a = com.pawnai.assistant.ui.coreAction(g, state, stage = false)
                            // No console TTS here: "repeat" while idle starts a session instead of speaking alone.
                            if (!app.runCommonCoreAction(context, a) { _, _ -> startVoice() }) when (a) {
                                com.pawnai.assistant.ui.CoreAction.START -> startVoice()
                                com.pawnai.assistant.ui.CoreAction.TOGGLE_HANDS_FREE ->
                                    com.pawnai.assistant.handsfree.HandsFree.set(context, !com.pawnai.assistant.handsfree.HandsFree.enabled(context))
                                com.pawnai.assistant.ui.CoreAction.OPEN_CHAT -> openApp()
                                else -> {}
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        startedAt = System.currentTimeMillis()
        startVoice()
    }

    /** Swipe up on the core: the full app (console / chat). */
    private fun openApp() {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        hide()
    }

    private fun openTimerDetail(id: String) {
        val i = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(AndroidTimerService.EXTRA_ID, id)
        context.startActivity(i)
        hide()
    }

    private fun startVoice() {
        if (app.session.running) return
        AssistantService.start(context, (context.applicationContext as com.pawnai.assistant.PawnApp).language.prior())
        // Close the overlay a moment after the voice session ends (silence, "stop", follow-up timeout).
        lifecycleScope.launch {
            app.session.state.drop(1).first { it == SessionState.Idle }
            // Details / live countdown: leave time to read; tap outside to close sooner.
            val lastCard = app.brain.turns.value.lastOrNull()?.card
            val hasDetails = lastCard is com.pawnai.assistant.sdk.Card.Message ||
                lastCard is com.pawnai.assistant.sdk.Card.Countdown ||
                app.timers.list().isNotEmpty()
            val hold = if (hasDetails) 30_000L else 1500L
            val idleAt = System.currentTimeMillis()
            // Scrolling through a long answer counts as reading: restart the wait from there.
            while (true) {
                val left = maxOf(idleAt, touchedAt) + hold - System.currentTimeMillis()
                if (left <= 0) break
                kotlinx.coroutines.delay(left)
            }
            if (!app.session.running) hide()
        }
    }

    override fun onHide() {
        if (app.session.running) AssistantService.stop(context, "overlay hidden")
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        super.onHide()
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }
}
