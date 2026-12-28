package com.pawnai.assistant.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudProgress
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudShape
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.LocalMotion
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.hudClock
import com.pawnai.assistant.ui.hud.neonGlow
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay

/** What is on now, for a list to light its row: changes with the track, not with every second. */
data class OnNow(val itemId: String = "", val key: String = "", val playing: Boolean = false)

@Composable
fun rememberOnNow(app: AppContainer): OnNow {
    val deck = app.playback.deck.collectAsState()
    val now by remember { derivedStateOf { deck.value.let { OnNow(it.current?.itemId.orEmpty(), it.queue.currentKey, it.playing) } } }
    return now
}

/** Where the music is, moving by itself between two reports. */
@Composable
fun rememberPosition(deck: Deck): State<Double> {
    val at = remember { mutableDoubleStateOf(deck.positionNow()) }
    val now by rememberUpdatedState(deck)
    LaunchedEffect(deck.playing, deck.positionS, deck.atMs, deck.queue.currentKey) {
        at.doubleValue = now.positionNow()
        while (now.playing) { delay(250); at.doubleValue = now.positionNow() }
    }
    return at
}

/** Three bars that dance while the track plays. */
@Composable
fun PlayingBars(playing: Boolean, modifier: Modifier = Modifier, color: Color = Pawn.Cyan, size: Dp = 16.dp) {
    val motion = LocalMotion.current
    var t by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing, motion) { if (playing && motion) while (true) withFrameNanos { t = it / 1_000_000 } }
    Canvas(modifier.size(size)) {
        val w = this.size.width / 5
        for (i in 0..2) {
            val wave = if (playing) 0.55f + 0.45f * sin((t / 1000f * (1.3f + i * 0.35f) + i * 0.4f) * 2 * PI.toFloat()) else 0.25f
            val h = this.size.height * wave.coerceAtLeast(0.15f)
            drawRect(color, Offset(i * w * 2, this.size.height - h), Size(w, h))
        }
    }
}

/** `artist · album`, or the show, or the collection. */
fun Track.credits(): String = when {
    podcast.isNotEmpty() -> podcast
    kind != "audio" -> listOf(collection, "article").first { it.isNotEmpty() }
    else -> listOf(artist, album).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { collection }
}

/** How long, or how much is left of what was started. */
fun LibraryEntry.length(): String {
    val s = track.seconds ?: return if (ready) "" else "not read aloud yet"
    val resumes = track.podcast.isNotEmpty() || track.kind != "audio"
    return if (resumes && positionS > 5 && positionS < s - 5) "${hudLength(s - positionS)} left" else hudLength(s)
}

/** 45 s, 3 min, 1 h 20: for things nobody seeks in. */
fun hudLength(seconds: Double): String {
    val m = (seconds / 60).toInt()
    return when { seconds < 60 -> "${seconds.toInt()} s"; m < 60 -> "$m min"; m % 60 == 0 -> "${m / 60} h"; else -> "${m / 60} h ${m % 60}" }
}

/** One track of a list. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    model: PlayerModel,
    entry: LibraryEntry,
    now: OnNow,
    modifier: Modifier = Modifier,
    /** Its number in an album; 0 = show the cover instead. */
    number: Int = 0,
    active: Boolean = now.itemId == entry.track.itemId,
    onMenu: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val t = entry.track
    val saved by model.app.downloads.items.collectAsState()
    val liked by model.app.likes.items.collectAsState()
    val download = saved[t.itemId]
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(onLongClickLabel = "options", onLongClick = onMenu, onClickLabel = "play", onClick = onClick)
                .background(if (active) Pawn.Cyan.copy(alpha = 0.08f) else Color.Transparent)
                .heightIn(min = 60.dp).padding(start = Space.l, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (number > 0) Box(Modifier.width(32.dp), contentAlignment = Alignment.CenterStart) {
                if (active) PlayingBars(now.playing) else HudText("$number", color = Pawn.Muted, style = HudType.label)
            } else Box(contentAlignment = Alignment.Center) {
                Cover(Art.of(t))
                if (active) Box(Modifier.size(48.dp).background(Pawn.Void.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) { PlayingBars(now.playing, size = 20.dp) }
            }
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                HudText(t.name, color = if (active) Pawn.Cyan else if (entry.ready) Pawn.Text else Pawn.Muted, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (t.itemId in liked) { HudIcon(HudIcons.HeartFull, "liked", tint = Pawn.Fault, size = 11.dp); Spacer(Modifier.width(5.dp)) }
                    if (download != null) {
                        HudIcon(if (download.done) HudIcons.Downloaded else HudIcons.Download, if (download.done) "on this phone" else "downloading", tint = if (download.failed) Pawn.Fault else if (download.done) Pawn.Speak else Pawn.Amber, size = 12.dp)
                        Spacer(Modifier.width(5.dp))
                    }
                    HudText(listOf(if (download?.waiting == true) "waiting for Wi-Fi" else t.credits(), entry.length()).filter { it.isNotEmpty() }.joinToString(" · "), color = Pawn.Muted, style = HudType.small, maxLines = 1)
                }
            }
            if (trailing != null) trailing() else HudIconButton(HudIcons.More, "Options for ${t.name}", tint = Pawn.Muted, size = 18.dp, onClick = onMenu)
        }
        val length = t.seconds ?: 0.0
        if (download != null && !download.done && !download.failed) HudProgress({ download.progress }, Modifier.padding(horizontal = Space.l), Pawn.Amber, 2.dp)
        else if (length > 0 && entry.positionS > 5 && (t.podcast.isNotEmpty() || t.kind != "audio")) HudProgress({ (entry.positionS / length).toFloat() }, Modifier.padding(start = 76.dp, end = Space.l), Pawn.CyanDim, 2.dp)
    }
}

/** A square with a name under it: an album, a show, a playlist. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(art: Art, title: String, sub: String, size: Dp, modifier: Modifier = Modifier, active: Boolean = false, progress: Float = 0f, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) = Column(
    modifier.width(size).combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = onClick),
) {
    Box(if (active) Modifier.neonGlow(Pawn.Cyan, HudShape, 6.dp) else Modifier) {
        Cover(art, size = size, shape = HudShape, edge = if (active) Pawn.Cyan else Pawn.Line)
        if (progress > 0f) HudProgress({ progress }, Modifier.align(Alignment.BottomCenter).padding(horizontal = 1.dp))
    }
    HudText(title, Modifier.padding(top = 6.dp), if (active) Pawn.Cyan else Pawn.Text, HudType.small, maxLines = 2)
    if (sub.isNotEmpty()) HudText(sub, color = Pawn.Muted, style = HudType.micro, maxLines = 1)
}

/** A row for the same things, when the grid is off. */
@Composable
fun SourceRow(art: Art, title: String, sub: String, active: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) = HudRow(
    title, Modifier.padding(horizontal = Space.l), subtitle = sub, active = active,
    leading = { Cover(art, size = 56.dp) }, trailing = { HudIcon(HudIcons.Chevron, null, tint = Pawn.Muted, size = 16.dp) },
    onLongClick = onLongClick, onClick = onClick,
)

/** The heading of a shelf, with the way to all of it. */
@Composable
fun ShelfHeader(text: String, action: String = "", onAction: () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(start = Space.l, end = Space.s, top = Space.m).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
) {
    SectionHeader(text, Modifier.weight(1f))
    if (action.isNotEmpty()) HudButton(action, quiet = true, color = Pawn.Muted, onClick = onAction)
}

/** What just happened, above the mini player, with the way back. */
@Composable
fun NoticeBar(model: PlayerModel, modifier: Modifier = Modifier) {
    val n = model.notice ?: return
    val c = if (n.fault) Pawn.Fault else Pawn.Amber
    Row(
        modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.xs).background(Pawn.Deck, HudShape).border(1.dp, c.copy(alpha = 0.7f), HudShape).heightIn(min = 44.dp).padding(start = Space.m, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        HudText(n.text, Modifier.weight(1f), Pawn.Text, HudType.small, maxLines = 2)
        n.act?.let { act -> HudButton(n.action, color = c, quiet = true) { model.clearNotice(); act() } }
    }
}

/** Elapsed on the left, length on the right. */
@Composable
fun Times(position: Double, length: Double, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth()) {
    HudText(hudClock(position), Modifier.weight(1f), Pawn.Muted, HudType.label)
    HudText(if (length > 0) "-" + hudClock((length - position).coerceAtLeast(0.0)) else "", Modifier.weight(1f), Pawn.Muted, HudType.label, textAlign = TextAlign.End)
}
