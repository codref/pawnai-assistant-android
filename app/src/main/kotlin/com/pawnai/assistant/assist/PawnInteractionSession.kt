package com.pawnai.assistant.assist

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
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

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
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
            kotlinx.coroutines.delay(if (hasDetails) 30_000 else 1500)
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
