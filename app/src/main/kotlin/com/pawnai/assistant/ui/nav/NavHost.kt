package com.pawnai.assistant.ui.nav

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Shows where [nav] is. Going deeper slides in from the right, going back the other way; the system's
 * back gesture shrinks the page under the finger before it commits. Scroll positions survive a detour.
 */
@Composable
fun NavHost(nav: Navigator, modifier: Modifier = Modifier, content: @Composable (Dest) -> Unit) {
    val pull = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val saved = rememberSaveableStateHolder()
    PredictiveBackHandler(enabled = nav.canGoBack) { events ->
        try {
            events.collect { pull.snapTo(it.progress) }
            nav.back()
            pull.snapTo(0f)
        } catch (e: CancellationException) {
            scope.launch { pull.animateTo(0f, tween(120)) }
            throw e
        }
    }
    AnimatedContent(
        nav.current to nav.depth,
        modifier = modifier,
        transitionSpec = {
            val dir = if (targetState.second >= initialState.second) 1 else -1
            (fadeIn(tween(140)) + slideInHorizontally(tween(180)) { dir * it / 10 }) togetherWith
                (fadeOut(tween(90)) + slideOutHorizontally(tween(140)) { -dir * it / 12 })
        },
        contentKey = { it.first.key },
        label = "nav",
    ) { (dest, _) ->
        Box(
            Modifier.graphicsLayer {
                if (dest == nav.current) {
                    val p = pull.value
                    scaleX = 1f - 0.08f * p
                    scaleY = 1f - 0.08f * p
                    alpha = 1f - 0.35f * p
                }
            },
        ) { saved.SaveableStateProvider(dest.key) { content(dest) } }
    }
}
