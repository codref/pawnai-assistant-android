package com.pawnai.assistant.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.player.QueueEntry
import com.pawnai.assistant.player.QueueRules
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.ui.hud.HudBusy
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudLargeShape
import com.pawnai.assistant.ui.hud.HudMenu
import com.pawnai.assistant.ui.hud.HudMenuItem
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudSheet
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudState
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.NeonTitle
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.Spectrum
import com.pawnai.assistant.ui.hud.coverBackdrop
import com.pawnai.assistant.ui.hud.hudClock
import com.pawnai.assistant.ui.hud.neonGlow
import com.pawnai.assistant.ui.hud.neonSweep
import com.pawnai.assistant.ui.hud.scanlines
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.Navigator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.add

/** The whole player, over every page: slides up from the mini player, pull it down to close. */
@Composable
fun NowPlaying(model: PlayerModel, open: Boolean, nav: Navigator, onClose: () -> Unit) {
    AnimatedVisibility(
        open, enter = slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(120)),
        exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(200)),
    ) {
        val deck by model.app.playback.deck.collectAsState()
        var queue by remember { mutableStateOf(false) }
        val pull = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val art = deckArt(model, deck)
        val tint = rememberTint(art)
        BackHandler { if (queue) queue = false else onClose() }
        LaunchedEffect(deck.empty) { if (deck.empty) onClose() }
        Column(
            Modifier.fillMaxSize().offset { IntOffset(0, pull.value.roundToInt()) }.coverBackdrop(tint).scanlines(0.02f)
                // Nothing under it takes the taps.
                .pointerInput(Unit) { detectTapGestures { } }
                .draggable(
                    rememberDraggableState { by -> scope.launch { pull.snapTo((pull.value + by).coerceAtLeast(0f)) } }, Orientation.Vertical, enabled = !queue,
                    onDragStopped = { speed -> if (pull.value > 420 || speed > 1600 && pull.value > 60) onClose() else pull.animateTo(0f) },
                )
                .safeDrawingPadding(),
        ) {
            TopBar(model, deck, queue, nav, { if (queue) queue = false else onClose() }, onClose)
            AnimatedContent(queue, Modifier.weight(1f), transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) }, label = "queue") { q ->
                if (q) QueueView(model, deck, nav, onClose) else Player(model, deck, art, tint) { queue = true }
            }
            NoticeBar(model)
        }
    }
}

@Composable
private fun TopBar(model: PlayerModel, deck: Deck, queue: Boolean, nav: Navigator, onDown: () -> Unit, onClose: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val entry = deck.current
    if (menu && entry != null) TrackSheet(model, LibraryEntry(entry.track().copy(coverUrl = Art.of(entry, model.app.device::absolute).url), entry.audio), { menu = false }, { s -> onClose(); nav.open(Dest.Music(s)) }, queued = true)
    if (naming) NameDialog("Save the queue", "", { naming = false }) { name -> naming = false; model.createPlaylist(name, deck.queue.entries.map { it.itemId }) }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        HudIconButton(if (queue) HudIcons.Back else HudIcons.Down, if (queue) "Back to the player" else "Close the player", onClick = onDown)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            HudLabel(if (queue) "queue" else if (deck.radio != null) "radio" else "playing from", style = HudType.micro)
            val from = entry?.let { e -> e.track().podcast.ifEmpty { e.album.ifEmpty { e.collection } } }.orEmpty().ifEmpty { "your library" }
            HudText(if (queue) "${deck.queue.entries.size} tracks" else deck.radio?.subtext ?: from, style = HudType.small, maxLines = 1)
        }
        if (queue) QueueMenu(model, deck) { naming = true }
        else if (entry != null) HudIconButton(HudIcons.More, "Options") { menu = true }
        else Spacer(Modifier.size(Space.touch))
    }
}

@Composable
private fun QueueMenu(model: PlayerModel, deck: Deck, onSave: () -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    val hub = model.app.playback
    HudIconButton(HudIcons.More, "Queue options", enabled = !deck.queue.empty) { open = true }
    HudMenu(open, { open = false }) {
        HudMenuItem("Save as a playlist", HudIcons.Playlist) { open = false; onSave() }
        if (deck.queue.index > 0) HudMenuItem("Clear what was played", HudIcons.Check) { open = false; model.queueEdit("cleared ${deck.queue.index} played") { hub.clearPlayed() } }
        HudMenuItem("Clear the queue", HudIcons.Trash, color = Pawn.Fault) { open = false; model.queueEdit("queue cleared") { hub.clear() } }
    }
}

private enum class Panel { SLEEP, SPEED, SOUND, DEVICES, CHAPTERS }

@Composable
private fun Player(model: PlayerModel, deck: Deck, art: Art, tint: Color, onQueue: () -> Unit) {
    val app = model.app
    val hub = app.playback
    val scope = rememberCoroutineScope()
    val entry = deck.current
    val radio = deck.radio
    val liked by app.likes.items.collectAsState()
    var panel by remember { mutableStateOf<Panel?>(null) }
    fun go(block: suspend () -> Unit) { scope.launch { block() } }
    when (panel) {
        Panel.SLEEP -> SleepSheet(model, deck) { panel = null }
        Panel.SPEED -> SpeedSheet(model, deck) { panel = null }
        Panel.SOUND -> SoundSheet(app) { panel = null }
        Panel.DEVICES -> DevicesSheet(model, deck) { panel = null }
        Panel.CHAPTERS -> entry?.let { ChapterSheet(it, deck, { at -> go { hub.seekTo(at) } }) { panel = null } }
        null -> {}
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = minOf(maxWidth - 48.dp, maxHeight * 0.46f)
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(0.5f))
            BigCover(model, deck, art, tint, side)
            Spectrum(hub::spectrum, Modifier.padding(top = Space.m).width(side).height(34.dp), tint, live = deck.playing && deck.here)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    NeonTitle(radio?.name ?: entry?.name.orEmpty(), style = HudType.display, color = Pawn.Hot, maxLines = 2)
                    HudText((radio?.nowPlaying ?: entry?.track()?.credits()).orEmpty(), color = tint, maxLines = 1)
                }
                if (entry != null) {
                    val on = entry.itemId in liked
                    HudIconButton(if (on) HudIcons.HeartFull else HudIcons.Heart, if (on) "Remove from Liked" else "Like", Modifier.neonSweep(on, Pawn.Fault), tint = if (on) Pawn.Fault else Pawn.Muted, size = 26.dp) { model.like(entry.itemId, !on) }
                }
            }
            if (entry != null) Scrubber(deck, entry, tint) { at -> go { hub.seekTo(at) } }
            else HudBusy(Modifier.padding(vertical = Space.xl), Pawn.Amber)
            Transport(deck, tint, ::go, model)
            val status = when {
                deck.error.isNotEmpty() -> deck.error to Pawn.Fault
                deck.waiting -> "waiting for the call audio to be free" to Pawn.Amber
                deck.buffering -> "buffering" to Pawn.Muted
                deck.sleep != null -> sleepText(deck).orEmpty() to Pawn.Think
                else -> "" to Pawn.Muted
            }
            HudText(status.first, Modifier.heightIn(min = 20.dp).padding(top = Space.xs), status.second, HudType.small, maxLines = 1)
            Spacer(Modifier.weight(0.6f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                HudButton(deck.remote.ifEmpty { "" }, color = if (deck.remote.isNotEmpty()) Pawn.Speak else Pawn.Muted, quiet = true, icon = HudIcons.Devices, modifier = Modifier.widthIn(min = 48.dp, max = 130.dp)) { panel = Panel.DEVICES }
                if (entry?.resumes == true) HudButton("${speedText(deck.speed)}×", color = if (deck.speed != 1f) Pawn.Cyan else Pawn.Muted, quiet = true, icon = HudIcons.Speed) { panel = Panel.SPEED }
                if (entry?.chapters?.isNotEmpty() == true) HudIconButton(HudIcons.Chapters, "Chapters", tint = Pawn.Muted) { panel = Panel.CHAPTERS }
                HudIconButton(HudIcons.Moon, "Sleep timer", tint = if (deck.sleep != null) Pawn.Think else Pawn.Muted) { panel = Panel.SLEEP }
                HudIconButton(HudIcons.Equaliser, "Sound", tint = Pawn.Muted) { panel = Panel.SOUND }
                if (radio == null) HudIconButton(HudIcons.Queue, "Queue", tint = Pawn.Muted, onClick = onQueue)
            }
            Spacer(Modifier.height(Space.s))
        }
    }
}

/** Swipe it for the next or the previous one. */
@Composable
private fun BigCover(model: PlayerModel, deck: Deck, art: Art, tint: Color, side: Dp) {
    val hub = model.app.playback
    val scope = rememberCoroutineScope()
    val x = remember { Animatable(0f) }
    val limit = with(LocalDensity.current) { side.toPx() }
    Box(
        Modifier.offset { IntOffset(x.value.roundToInt(), 0) }.graphicsLayer { rotationZ = x.value / limit * 4f; alpha = 1f - abs(x.value) / limit * 0.6f }
            .neonGlow(tint, HudLargeShape, 12.dp).draggable(
                rememberDraggableState { by -> scope.launch { x.snapTo((x.value + by).coerceIn(-limit, limit)) } }, Orientation.Horizontal, enabled = deck.radio == null,
                onDragStopped = { speed ->
                    val dir = if (x.value < -limit * 0.3f || speed < -1500) -1 else if (x.value > limit * 0.3f || speed > 1500) 1 else 0
                    if (dir != 0) { x.animateTo(dir * limit, tween(120)); if (dir < 0) hub.next() else hub.prev(); x.snapTo(-dir * limit * 0.5f) }
                    x.animateTo(0f)
                },
            ),
    ) { Cover(art, size = side, shape = HudLargeShape, edge = tint.copy(alpha = 0.9f)) }
}

@Composable
private fun Scrubber(deck: Deck, entry: QueueEntry, tint: Color, onSeek: (Double) -> Unit) {
    val at by rememberPosition(deck)
    val length = deck.durationS
    var held by remember(entry.key) { mutableStateOf<Float?>(null) }
    val shown = held?.times(length) ?: at
    val chapter = entry.chapters.lastOrNull { it.startS <= shown + 0.5 }
    if (chapter != null) HudText(chapter.title, Modifier.fillMaxWidth().padding(top = Space.xs), Pawn.Muted, HudType.small, maxLines = 1)
    HudSlider(
        if (length > 0) (shown / length).toFloat().coerceIn(0f, 1f) else 0f, { held = it }, enabled = length > 0, color = tint, label = "Position",
        marks = if (length > 0) entry.chapters.filter { it.startS > 1 }.map { (it.startS / length).toFloat() } else emptyList(),
        buffered = if (length > 0) (deck.bufferedS / length).toFloat() else 0f,
        onDone = { held?.let { onSeek(it * length) }; held = null },
    )
    Times(shown, length, Modifier.padding(horizontal = 6.dp).offset(y = (-8).dp))
}

@Composable
private fun Transport(deck: Deck, tint: Color, go: (suspend () -> Unit) -> Unit, model: PlayerModel) {
    val hub = model.app.playback
    val queue = deck.queue
    val media = deck.radio == null
    val talk = deck.current?.resumes == true
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        if (!media) { Spacer(Modifier.size(Space.touch)) }
        else if (talk) HudIconButton(HudIcons.Rewind, "Back 15 seconds", size = 26.dp) { go { hub.seekBy(-15) } }
        else HudIconButton(HudIcons.Shuffle, if (queue.shuffle) "Shuffle is on" else "Shuffle is off", Modifier.neonSweep(queue.shuffle), tint = if (queue.shuffle) Pawn.Cyan else Pawn.Muted) { go { hub.setShuffle(!queue.shuffle) } }
        HudIconButton(HudIcons.Prev, "Previous", tint = Pawn.Text, enabled = media, size = 30.dp, touch = 56.dp) { go { hub.prev() } }
        Box(
            Modifier.size(72.dp).background(tint.copy(alpha = 0.16f), HudLargeShape).border(1.5.dp, tint, HudLargeShape).neonGlow(tint, HudLargeShape, 9.dp)
                .clickable(role = Role.Button, onClickLabel = if (deck.playing) "pause" else "play") { go { hub.toggle() } },
            contentAlignment = Alignment.Center,
        ) { HudIcon(if (deck.playing) HudIcons.Pause else HudIcons.Play, if (deck.playing) "Pause" else "Play", tint = Pawn.Hot, size = 34.dp) }
        HudIconButton(HudIcons.Next, "Next", tint = Pawn.Text, enabled = media, size = 30.dp, touch = 56.dp) { go { hub.next() } }
        if (!media) HudIconButton(HudIcons.Stop, "Stop the radio", tint = Pawn.Muted) { go { hub.stop() } }
        else if (talk) HudIconButton(HudIcons.Forward, "Forward 30 seconds", size = 26.dp) { go { hub.seekBy(30) } }
        else HudIconButton(
            if (queue.repeat == RepeatMode.ONE) HudIcons.RepeatOne else HudIcons.Repeat, "Repeat: ${queue.repeat.wire}", Modifier.neonSweep(queue.repeat), tint = if (queue.repeat == RepeatMode.OFF) Pawn.Muted else Pawn.Cyan,
        ) { go { hub.setRepeat(queue.repeat.next) } }
    }
}

@Composable
private fun ChapterSheet(entry: QueueEntry, deck: Deck, onSeek: (Double) -> Unit, onDismiss: () -> Unit) = HudSheet(onDismiss, "Chapters") {
    val at by rememberPosition(deck)
    val now = entry.chapters.indexOfLast { it.startS <= at + 0.5 }
    entry.chapters.forEachIndexed { i, c ->
        HudRow(c.title, active = i == now, leading = { HudText(hudClock(c.startS), color = Pawn.Muted, style = HudType.label) }) { onSeek(c.startS); onDismiss() }
    }
}

/** What was played, what is on, what comes: drag to reorder, swipe to drop. */
@Composable
private fun QueueView(model: PlayerModel, deck: Deck, nav: Navigator, onClose: () -> Unit) {
    val hub = model.app.playback
    val scope = rememberCoroutineScope()
    val now = rememberOnNow(model.app)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (deck.queue.index - 1).coerceAtLeast(0))
    // While a row is in the hand the list shows where it would land, not yet where it is.
    var moving by remember { mutableStateOf<List<QueueEntry>?>(null) }
    val rows = moving ?: deck.queue.entries
    val order = rememberReorder(
        state,
        onMove = { key, over ->
            val list = (moving ?: deck.queue.entries).toMutableList()
            val from = list.indexOfFirst { it.key == key }
            val to = list.indexOfFirst { it.key == over }
            if (from >= 0 && to >= 0) { list.add(to, list.removeAt(from)); moving = list }
        },
        onDrop = { key ->
            moving?.let { list ->
                val before = list.getOrNull(list.indexOfFirst { it.key == key } + 1)?.key.orEmpty()
                scope.launch { hub.moveKey(key as String, before); moving = null }
            }
        },
    )
    var menu by remember { mutableStateOf<QueueEntry?>(null) }
    fun entry(e: QueueEntry) = LibraryEntry(e.track().copy(coverUrl = Art.of(e, model.app.device::absolute).url), e.audio, e.resumeS)
    menu?.let { e ->
        TrackSheet(model, entry(e), { menu = null }, { s -> onClose(); nav.open(Dest.Music(s)) }, MenuExtra("Remove from the queue") { model.queueEdit("removed ${e.name}") { hub.removeKeys(setOf(e.key)) } }, queued = true)
    }
    if (rows.isEmpty()) { HudState("The queue is empty", icon = HudIcons.Queue); return }
    val left = QueueRules.remainingS(deck.queue, deck.positionS)
    Column(Modifier.fillMaxSize()) {
        HudText("${hudLength(left)} to go" + if (deck.queue.shuffle) " · shuffled" else "", Modifier.padding(horizontal = Space.l), Pawn.Muted, HudType.small)
        LazyColumn(Modifier.weight(1f), state, contentPadding = PaddingValues(bottom = Space.xl)) {
            itemsIndexed(rows, key = { _, e -> e.key }, contentType = { _, _ -> Reorder.ROW }) { i, e ->
                SwipeAway({ model.queueEdit("removed ${e.name}") { hub.removeKeys(setOf(e.key)) } }, Modifier.reordered(order, e.key)) {
                    TrackRow(
                        model, entry(e), now, Modifier.background(Pawn.Void.copy(alpha = 0.35f)).alpha(if (i < rows.indexOfFirst { it.key == deck.queue.currentKey }) 0.5f else 1f),
                        active = e.key == now.key, onMenu = { menu = e }, trailing = { DragHandle(order, e.key) },
                    ) { scope.launch { hub.jump(e.key) } }
                }
            }
        }
    }
}
