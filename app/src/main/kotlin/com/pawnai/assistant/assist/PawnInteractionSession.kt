package com.pawnai.assistant.assist

import android.content.Context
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
import com.pawnai.assistant.PawnApp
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

    private fun startVoice() {
        if (app.session.running) return
        AssistantService.start(context, Lang.IT)
        // Close the overlay a moment after the voice session ends (silence, "stop", follow-up timeout).
        lifecycleScope.launch {
            app.session.state.drop(1).first { it == SessionState.Idle }
            // Details on screen (a card on the last turn): leave time to read them; tap outside to close sooner.
            val hasDetails = app.brain.turns.value.lastOrNull()?.card is com.pawnai.assistant.sdk.Card.Message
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
