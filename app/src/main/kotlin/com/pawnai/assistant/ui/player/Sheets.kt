package com.pawnai.assistant.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.playback.QueueLink
import com.pawnai.assistant.player.Sleep
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.ui.hud.HudAction
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudDialog
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLine
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudRule
import com.pawnai.assistant.ui.hud.HudSheet
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import com.pawnai.assistant.ui.hud.hudClock
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A line of its own in a track's menu: "remove from this playlist". */
class MenuExtra(val text: String, val danger: Boolean = true, val act: () -> Unit)

/** Everything that can be done with one track. */
@Composable
fun TrackSheet(model: PlayerModel, entry: LibraryEntry, onDismiss: () -> Unit, onOpen: (Source) -> Unit, extra: MenuExtra? = null, queued: Boolean = false) {
    val t = entry.track
    val liked by model.app.likes.items.collectAsState()
    val saved by model.app.downloads.items.collectAsState()
    var picking by remember { mutableStateOf(false) }
    if (picking) { PlaylistSheet(model, listOf(t.itemId), t.name, onDismiss); return }
    fun act(block: () -> Unit): () -> Unit = { onDismiss(); block() }
    HudSheet(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(Art.of(t), size = 64.dp)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                HudText(t.name, style = HudType.lead, maxLines = 2)
                HudText(listOf(t.credits(), entry.length()).filter { it.isNotEmpty() }.joinToString(" · "), color = Pawn.Muted, style = HudType.small, maxLines = 2)
            }
        }
        HudRule()
        val on = t.itemId in liked
        HudAction(if (on) HudIcons.HeartFull else HudIcons.Heart, if (on) "Liked" else "Like", if (on) Pawn.Fault else Pawn.Text, onClick = act { model.like(t.itemId, !on) })
        if (!queued) {
            HudAction(HudIcons.Next, "Play next", onClick = act { model.enqueue(listOf(entry), next = true) })
            HudAction(HudIcons.Queue, "Add to the queue", onClick = act { model.enqueue(listOf(entry), next = false) })
        }
        HudAction(HudIcons.Plus, "Add to a playlist") { picking = true }
        val here = saved[t.itemId]
        if (here != null) HudAction(HudIcons.Trash, if (here.done) "Remove from this phone" else "Stop the download", onClick = act { model.removeDownloads(listOf(t)) })
        else if (entry.ready) HudAction(HudIcons.Download, "Download", onClick = act { model.download(listOf(entry)) })
        if (t.podcast.isNotEmpty()) HudAction(HudIcons.Podcast, "Go to ${t.podcast}", onClick = act { onOpen(Source.Show(t.podcast)) })
        else {
            if (t.album.isNotEmpty()) HudAction(HudIcons.Album, "Go to the album", detail = t.album, onClick = act { onOpen(Source.Album(t.album, t.artist)) })
            if (t.artist.isNotEmpty() && t.kind == "audio") HudAction(HudIcons.Artist, "Go to the artist", detail = t.artist, onClick = act { onOpen(Source.Artist(t.artist)) })
        }
        extra?.let { HudAction(HudIcons.Close, it.text, if (it.danger) Pawn.Fault else Pawn.Text, onClick = act(it.act)) }
    }
}

/** Pick a playlist for [itemIds], or make one. */
@Composable
fun PlaylistSheet(model: PlayerModel, itemIds: List<String>, what: String, onDismiss: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NameDialog("New playlist", "", onDismiss) { name -> onDismiss(); model.createPlaylist(name, itemIds) }
        return
    }
    HudSheet(onDismiss, "Add to a playlist") {
        HudText(what, color = Pawn.Muted, style = HudType.small, maxLines = 1)
        HudAction(HudIcons.Plus, "New playlist", Pawn.Cyan) { naming = true }
        model.playlists.filterNot { it.liked }.forEach { p ->
            HudRow(
                p.name, subtitle = "${p.count} tracks" + if (itemIds.size == 1 && itemIds[0] in p.itemIds) " · already there" else "",
                leading = { Cover(Art.of(Source.of(p)), size = 44.dp) },
            ) { onDismiss(); model.addToPlaylist(p, itemIds) }
        }
    }
}

@Composable
fun NameDialog(title: String, value: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(value) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); runCatching { focus.requestFocus() } }
    HudDialog(title, onDismiss, "Save", onConfirm = { onDone(name) }, enabled = name.isNotBlank()) {
        HudLine(name, { name = it.take(80) }, "name", focus = focus) { if (name.isNotBlank()) onDone(name) }
    }
}

private val MINUTES = listOf(5, 10, 15, 30, 45, 60, 90)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepSheet(model: PlayerModel, deck: Deck, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val hub = model.app.playback
    fun set(block: suspend () -> Unit) { scope.launch { block(); onDismiss() } }
    HudSheet(onDismiss, "Sleep timer", accent = Pawn.Think) {
        HudText(sleepText(deck) ?: "The sound fades out and stops by itself.", color = Pawn.Muted, style = HudType.small)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            MINUTES.forEach { m -> HudChoice("$m min", false, color = Pawn.Think) { set { hub.sleepIn(m) } } }
        }
        if (deck.radio == null) {
            HudAction(HudIcons.Music, "At the end of this one", if (deck.sleep == Sleep.EndOfTrack) Pawn.Think else Pawn.Text) { set { hub.sleepAtEnd() } }
            if (deck.current?.chapters?.isNotEmpty() == true) {
                HudAction(HudIcons.Chapters, "At the end of this chapter", if (deck.sleep is Sleep.EndOfChapter) Pawn.Think else Pawn.Text) { set { hub.sleepAtEnd(chapter = true) } }
            }
        }
        if (deck.sleep != null) HudAction(HudIcons.Close, "Turn the timer off", Pawn.Amber) { set { hub.sleepIn(0) } }
    }
}

/** "stops in 12:40"; null with no timer. */
@Composable
fun sleepText(deck: Deck): String? {
    val sleep = deck.sleep ?: return null
    if (sleep !is Sleep.At) return if (sleep == Sleep.EndOfTrack) "stops after this one" else "stops after this chapter"
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sleep) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    return "stops in " + hudClock(((sleep.atMs - now) / 1000.0).coerceAtLeast(0.0))
}

private val SPEEDS = listOf(0.8f, 1f, 1.2f, 1.5f, 1.75f, 2f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeedSheet(model: PlayerModel, deck: Deck, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var speed by remember { mutableFloatStateOf(deck.speed) }
    fun set(v: Float) { speed = v; scope.launch { model.app.playback.setSpeed(v) } }
    HudSheet(onDismiss, "Speed") {
        HudText("${speedText(speed)}×", style = HudType.hero, color = Pawn.Cyan)
        HudSlider(speed, { speed = (it * 20).roundToInt() / 20f }, valueRange = 0.5f..3f, label = "Speed", onDone = { set(speed) })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) { SPEEDS.forEach { s -> HudChoice("${speedText(s)}×", s == speed) { set(s) } } }
        HudText("Podcasts and articles only: music always plays at its own speed.", color = Pawn.Muted, style = HudType.small)
    }
}

fun speedText(v: Float): String = if (v == v.toInt().toFloat()) "${v.toInt()}" else "%.2f".format(Locale.ROOT, v).trimEnd('0')

/** Where the sound comes from, and the way to bring it here. */
@Composable
fun DevicesSheet(model: PlayerModel, deck: Deck, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    HudSheet(onDismiss, "Playing on") {
        HudRow(
            "This phone", active = deck.here, subtitle = if (deck.here) (if (deck.playing) "playing" else "paused") else "",
            leading = { HudIcon(HudIcons.Phone, null, tint = if (deck.here) Pawn.Cyan else Pawn.Muted) },
        )
        if (deck.remote.isNotEmpty()) {
            HudRow(
                deck.remote, active = true, color = Pawn.Speak, subtitle = (if (deck.playing) "playing" else "paused") + " · the controls here work there",
                leading = { HudIcon(HudIcons.Devices, null, tint = Pawn.Speak) },
            )
            HudButton("Play here", Modifier.fillMaxWidth(), filled = true, icon = HudIcons.Phone) { scope.launch { model.app.playback.playHere(); onDismiss() } }
        }
        HudRule()
        HudText(
            when (deck.link) {
                QueueLink.ALONE -> "This queue is only on this phone. It is shared with the portal and the laptop once pawn-server is up to date and this phone is linked."
                QueueLink.OFFLINE -> "Pawn cannot be reached. What is played and queued here is passed on as soon as it is back."
                else -> "One queue for the phone, the portal and the laptop: press \"Play here\" on any of them to move the sound."
            },
            color = Pawn.Muted, style = HudType.small,
        )
    }
}
