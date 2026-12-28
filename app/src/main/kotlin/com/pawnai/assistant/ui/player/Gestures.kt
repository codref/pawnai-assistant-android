package com.pawnai.assistant.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Rows moved by their handle. While a row is in the hand the list itself is reordered under it
 * ([onMove], by row key); [onDrop] says where it was let go.
 */
class Reorder(private val list: LazyListState, private val onMove: (key: Any, over: Any) -> Unit, private val onDrop: (key: Any) -> Unit) {
    var held by mutableStateOf<Any?>(null)
        private set
    /** How far the finger has carried the row from where the list has it. */
    var offset by mutableFloatStateOf(0f)
        private set
    internal var edge by mutableFloatStateOf(0f)
        private set

    private fun row(key: Any?) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    fun start(key: Any) { held = key; offset = 0f }

    fun drag(by: Float) {
        offset += by
        settle()
        val row = row(held) ?: return
        val top = row.offset + offset
        val view = list.layoutInfo
        edge = when {
            top < view.viewportStartOffset + row.size / 2 -> -1f
            top + row.size > view.viewportEndOffset - row.size / 2 -> 1f
            else -> 0f
        }
    }

    /** Swap with the row the held one now covers by half. */
    internal fun settle() {
        val row = row(held) ?: return
        val middle = row.offset + offset + row.size / 2
        val over = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != held && it.contentType == ROW && middle.toInt() in it.offset..(it.offset + it.size) } ?: return
        val passed = if (over.index > row.index) middle > over.offset + over.size / 2 else middle < over.offset + over.size / 2
        if (!passed) return
        offset += if (over.index > row.index) -over.size.toFloat() else over.size.toFloat()
        onMove(row.key, over.key)
    }

    fun end() { held?.let(onDrop); held = null; offset = 0f; edge = 0f }

    companion object {
        /** The content type of the rows that can change places. */
        const val ROW = "row"
    }
}

@Composable
fun rememberReorder(list: LazyListState, onMove: (key: Any, over: Any) -> Unit, onDrop: (key: Any) -> Unit): Reorder {
    val move by rememberUpdatedState(onMove)
    val drop by rememberUpdatedState(onDrop)
    val state = remember(list) { Reorder(list, { a, b -> move(a, b) }, { drop(it) }) }
    // Held near an end of the list: scroll on.
    LaunchedEffect(state.edge) {
        while (state.edge != 0f) {
            withFrameNanos { }
            val moved = list.scrollBy(state.edge * 14f)
            if (moved != 0f) state.settle() else break
        }
    }
    return state
}

/** Draw the row [key] where the finger has it. */
fun Modifier.reordered(state: Reorder, key: Any): Modifier =
    if (state.held != key) this else zIndex(1f).graphicsLayer { translationY = state.offset; scaleX = 1.02f; scaleY = 1.02f }.background(Pawn.Deck)

/** The grip of a row that can be moved. */
@Composable
fun DragHandle(state: Reorder, key: Any) {
    val haptic = LocalHapticFeedback.current
    Box(
        Modifier.size(Space.touch).pointerInput(state, key) {
            detectDragGestures(
                onDragStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); state.start(key) },
                onDragEnd = state::end, onDragCancel = state::end,
            ) { change, by -> change.consume(); state.drag(by.y) }
        },
        contentAlignment = Alignment.Center,
    ) { HudIcon(HudIcons.Drag, "Drag to move", tint = Pawn.Muted, size = 18.dp) }
}

/** Swipe left to take the row away. */
@Composable
fun SwipeAway(onGone: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val x = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var width by remember { mutableFloatStateOf(1f) }
    val gone by rememberUpdatedState(onGone)
    Box(modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat() }) {
        if (x.value < 0f) Box(Modifier.matchParentSize().background(Pawn.Fault.copy(alpha = 0.18f)).padding(end = Space.l), contentAlignment = Alignment.CenterEnd) {
            HudIcon(HudIcons.Trash, null, tint = Pawn.Fault)
        }
        Box(
            Modifier.offset { IntOffset(x.value.roundToInt(), 0) }.draggable(
                rememberDraggableState { by -> scope.launch { x.snapTo((x.value + by).coerceIn(-width, 0f)) } },
                Orientation.Horizontal, enabled = enabled,
                onDragStopped = { speed ->
                    if (x.value < -width * 0.4f || speed < -1800f && x.value < -width * 0.12f) { x.animateTo(-width); gone(); x.snapTo(0f) } else x.animateTo(0f)
                },
            ),
            content = content,
        )
    }
}
