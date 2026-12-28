package com.pawnai.assistant.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudProgress
import com.pawnai.assistant.ui.hud.HudShape
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.neonGlow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * What is on, at the foot of every page: tap or pull it up for the whole player, swipe it sideways to
 * change track. Gone when there is nothing to play, and while the keyboard is up.
 */
@Composable
fun MiniPlayer(model: PlayerModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val app = model.app
    val deck by app.playback.deck.collectAsState()
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(modifier.fillMaxWidth()) {
        NoticeBar(model)
        if (deck.empty || typing) return@Column
        val scope = rememberCoroutineScope()
        val entry = deck.current
        val radio = deck.radio
        val accent = if (deck.remote.isNotEmpty()) Pawn.Speak else if (radio != null) Pawn.Amber else Pawn.Cyan
        val x = remember { Animatable(0f) }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Space.s, vertical = Space.xs).background(Pawn.Deck, HudShape).border(1.dp, accent.copy(alpha = 0.55f), HudShape).neonGlow(accent.copy(alpha = 0.6f), HudShape, 4.dp)
                .clickable(onClickLabel = "open the player", onClick = onOpen)
                .pointerInput(Unit) {
                    var up = 0f
                    detectVerticalDragGestures(onDragStart = { up = 0f }, onDragEnd = { if (up < -24.dp.toPx()) onOpen() }) { c, by -> c.consume(); up += by }
                }
                .draggable(
                    rememberDraggableState { by -> scope.launch { x.snapTo((x.value + by * 0.6f).coerceIn(-260f, 260f)) } }, Orientation.Horizontal, enabled = radio == null,
                    onDragStopped = { if (x.value < -110) app.playback.next() else if (x.value > 110) app.playback.prev(); x.animateTo(0f) },
                ),
        ) {
            Row(Modifier.padding(start = 7.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(deckArt(model, deck), size = 44.dp)
                Column(Modifier.weight(1f).padding(horizontal = Space.m).offset { IntOffset(x.value.roundToInt(), 0) }.alpha(1f - (abs(x.value) / 320f))) {
                    HudText(radio?.name ?: entry?.name ?: "Nothing picked", maxLines = 1)
                    val sub = when {
                        deck.error.isNotEmpty() -> deck.error
                        deck.remote.isNotEmpty() -> "on ${deck.remote}"
                        deck.waiting -> "waiting for the call audio"
                        radio != null -> radio.nowPlaying.ifEmpty { "radio" }
                        else -> entry?.track()?.credits().orEmpty()
                    }
                    if (sub.isNotEmpty()) HudText(sub, color = if (deck.error.isNotEmpty()) Pawn.Fault else if (deck.remote.isNotEmpty()) accent else Pawn.Muted, style = HudType.small, maxLines = 1)
                }
                HudIconButton(if (deck.playing) HudIcons.Pause else HudIcons.Play, if (deck.playing) "Pause" else "Play", tint = accent, size = 24.dp) { scope.launch { app.playback.toggle() } }
                if (radio == null) HudIconButton(HudIcons.Next, "Next", tint = Pawn.Muted, size = 20.dp) { scope.launch { app.playback.next() } }
                else HudIconButton(HudIcons.Stop, "Stop the radio", tint = Pawn.Muted, size = 20.dp) { scope.launch { app.playback.stop() } }
            }
            if (radio == null && deck.durationS > 0) {
                val at by rememberPosition(deck)
                HudProgress({ (at / deck.durationS).toFloat() }, Modifier.padding(start = 10.dp), accent, 2.dp)
            }
        }
    }
}

/** The picture of what is on. */
fun deckArt(model: PlayerModel, deck: Deck): Art {
    val radio = deck.radio ?: return deck.current?.let { Art.of(it, model.app.device::absolute) } ?: Art("", "", "pawn|")
    return Art("radio:${radio.id}", radio.logo, "${radio.name}|radio")
}
