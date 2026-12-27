package com.pawnai.assistant.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.playback.HistoryEntry
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudCard
import com.pawnai.assistant.ui.hud.HudChip
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudProgress
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.NeonTitle
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.hudClock
import com.pawnai.assistant.ui.hud.rememberBlink
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Player page (swipe right from the Console): what plays now with full transport, the Pawn
 * library to browse (collections, shelves, search), the queue, everything played on this phone (tap
 * to play it again) and the radio presets and recents.
 * The Console keeps its small now-playing card; this is where playback is managed.
 */
@Composable
fun PlayerScreen(app: AppContainer, onBack: () -> Unit) {
    val st by app.playback.state.collectAsState()
    val history by app.playback.history.entries.collectAsState()
    val config by app.playbackSettings.config.collectAsState()
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable {
        mutableStateOf(
            when (st.source) {
                PlaybackSource.RADIO -> TAB_RADIO
                PlaybackSource.MEDIA -> TAB_QUEUE
                PlaybackSource.NONE -> TAB_LIBRARY
            },
        )
    }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf("") }
    LaunchedEffect(notice) { if (notice.isNotEmpty()) { delay(4000); notice = "" } }
    val browser = remember { LibraryBrowser(app.library, scope) }
    LaunchedEffect(tab) { if (tab == TAB_LIBRARY && browser.overview == null) browser.refresh() }
    LaunchedEffect(browser.search) {
        val q = browser.search.trim()
        if (q.length < 2) return@LaunchedEffect
        delay(400)
        browser.open(Listing("“$q”", query = q))
    }

    /** Library entries → tracks (narrating the ones without audio), then [go] with them. */
    fun enqueue(entries: List<LibraryEntry>, key: String, go: suspend (List<Track>) -> String) {
        if (busy.isNotEmpty() || entries.isEmpty()) return
        busy = key
        scope.launch {
            val lang = app.language.state.value.current
            val (tracks, narrating) = browser.library.tracksFor(entries, lang)
            val done = if (tracks.isNotEmpty()) go(tracks) else ""
            val later = if (narrating > 0) "narrating $narrating · joins the queue when ready" else ""
            notice = listOf(done, later).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "nothing to play" }
            busy = ""
        }
    }
    val actions = LibraryActions(
        play = { list -> enqueue(list, list.first().track.itemId) { app.playback.playQueue(it); "" } },
        next = { e ->
            enqueue(listOf(e), e.track.itemId) {
                val playing = app.playback.state.value.source == PlaybackSource.MEDIA
                app.playback.playNext(it); if (playing) "up next: ${it.first().title}" else ""
            }
        },
        add = { list ->
            enqueue(list, list.first().track.itemId) {
                val playing = app.playback.state.value.source == PlaybackSource.MEDIA
                app.playback.playQueue(it, append = true); if (playing) "queued ${it.size}" else ""
            }
        },
        playAll = { shuffle ->
            if (busy.isEmpty()) scope.launch {
                val all = browser.all()
                enqueue(if (shuffle) all.shuffled() else all, "all") { app.playback.playQueue(it); "" }
            }
        },
        queueAll = {
            if (busy.isEmpty()) scope.launch {
                val all = browser.all()
                enqueue(all, "all") { app.playback.playQueue(it, append = true); "queued ${it.size}" }
            }
        },
    )

    fun replay(e: HistoryEntry) {
        if (busy.isNotEmpty()) return
        busy = e.key
        scope.launch {
            app.playback.replay(e)?.let { notice = it }
            busy = ""
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            NeonTitle("PLAYER", modifier = Modifier.weight(1f))
            HudButton("console ›", quiet = true, onClick = onBack)
        }
        NowPlaying(app, st)
        if (notice.isNotEmpty()) HudLabel(notice, color = Pawn.Amber, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val qn = if (st.source == PlaybackSource.MEDIA) " ${st.total}" else ""
            HudChip("LIBRARY", Pawn.Cyan, filled = tab == TAB_LIBRARY) {
                if (tab == TAB_LIBRARY && browser.listing != null) browser.back()
                tab = TAB_LIBRARY
            }
            HudChip("QUEUE$qn", Pawn.Cyan, filled = tab == TAB_QUEUE) { tab = TAB_QUEUE }
            HudChip("HISTORY", Pawn.Cyan, filled = tab == TAB_HISTORY) { tab = TAB_HISTORY }
            HudChip("RADIO", Pawn.Cyan, filled = tab == TAB_RADIO) { tab = TAB_RADIO }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (tab) {
                TAB_LIBRARY -> libraryTab(browser, st, busy, actions)
                TAB_QUEUE -> {
                    if (st.source != PlaybackSource.MEDIA || st.queue.isEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                HudLabel("nothing queued · pick from the library, ask “metti la mia musica”, or replay")
                                if (app.playback.history.lastQueue.isNotEmpty()) {
                                    HudButton("replay last queue (${app.playback.history.lastQueue.size})", enabled = busy.isEmpty()) {
                                        busy = "queue"
                                        scope.launch { app.playback.replayLastQueue()?.let { notice = it }; busy = "" }
                                    }
                                }
                            }
                        }
                    } else {
                        itemsIndexed(st.queue, key = { i, t -> "$i:${t.itemId}:${t.url}" }) { i, t ->
                            QueueRow(
                                title = t.title, sub = listOf(t.artist, t.collection).filter { it.isNotBlank() }.joinToString(" · "),
                                seconds = t.seconds, current = i == st.index, first = i == 0, last = i == st.queue.lastIndex,
                                onPlay = { scope.launch { app.playback.skipTo(i) } },
                                onUp = { scope.launch { app.playback.move(i, i - 1) } },
                                onDown = { scope.launch { app.playback.move(i, i + 1) } },
                                onRemove = { scope.launch { app.playback.removeAt(i) } },
                            )
                        }
                    }
                }
                TAB_HISTORY -> {
                    if (history.isEmpty()) item { HudLabel("nothing played on this phone yet") }
                    items(history, key = { it.key }) { e ->
                        HistoryRow(e, now = isNow(st, e), loading = busy == e.key, onPlay = { replay(e) }, onForget = { app.playback.history.remove(e.key) })
                    }
                }
                else -> {
                    val presets = config.presets.entries.toList()
                    if (presets.isNotEmpty()) {
                        item { HudLabel("presets", style = HudType.micro) }
                        items(presets, key = { "p:" + it.key }) { (name, id) ->
                            val known = history.firstOrNull { it.radio && it.id == id }
                            val e = known ?: HistoryEntry(HistoryEntry.KIND_RADIO, id, name.replaceFirstChar { it.uppercase() })
                            HistoryRow(e, now = isNow(st, e), loading = busy == e.key, onPlay = { replay(e) }, onForget = null)
                        }
                    }
                    val recents = history.filter { it.radio && it.id !in config.presets.values }
                    item { HudLabel(if (recents.isEmpty()) "no recent stations · ask “metti radio deejay”" else "recent", style = HudType.micro) }
                    items(recents, key = { "r:" + it.key }) { e ->
                        HistoryRow(e, now = isNow(st, e), loading = busy == e.key, onPlay = { replay(e) }, onForget = { app.playback.history.remove(e.key) })
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

private const val TAB_QUEUE = 0
private const val TAB_HISTORY = 1
private const val TAB_RADIO = 2
private const val TAB_LIBRARY = 3

private fun isNow(st: PlaybackState, e: HistoryEntry) = when (st.source) {
    PlaybackSource.RADIO -> e.radio && e.id == st.stationId
    PlaybackSource.MEDIA -> !e.radio && st.queue.getOrNull(st.index)?.itemId == e.id
    PlaybackSource.NONE -> false
}

@Composable
private fun NowPlaying(app: AppContainer, st: PlaybackState) {
    val scope = rememberCoroutineScope()
    val radio = st.source == PlaybackSource.RADIO
    val accent = when {
        !st.playing -> Pawn.CyanDim
        st.error.isNotBlank() -> Pawn.Fault
        radio -> Pawn.Amber
        else -> Pawn.Cyan
    }
    HudCard(accent) {
        if (!st.playing) {
            HudLabel("idle")
            HudText("Nothing playing", modifier = Modifier.padding(vertical = 4.dp), style = HudType.lead)
            HudLabel("library, history and radio below", style = HudType.micro)
            return@HudCard
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(if (radio) st.logo else "", st.title, accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val status = when {
                    st.waiting -> "waiting for the headset"
                    st.paused -> "paused"
                    st.ducked -> "ducked"
                    else -> if (radio) "live" else "playing"
                }
                HudLabel((if (radio) "radio" else "library") +
                        (if (!radio && st.total > 1) " · ${st.index + 1}/${st.total}" else "") + " · " + status, color = if (radio && !st.paused) Pawn.Amber.copy(alpha = rememberBlink()) else Pawn.Muted, style = HudType.micro)
                HudText(st.title.ifEmpty { "…" }, maxLines = 2, style = HudType.lead)
                val sub = if (radio) listOf(st.nowPlaying, st.subtext).firstOrNull { it.isNotBlank() }.orEmpty()
                else listOf(st.artist, st.collection).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) HudText(sub, color = Pawn.Muted, maxLines = 2)
            }
        }
        if (st.error.isNotBlank()) HudText(st.error, color = Pawn.Fault, modifier = Modifier.padding(top = 4.dp), style = HudType.small)
        if (st.canSeek && st.durationS > 0) Scrubber(st) { s -> scope.launch { app.playback.seekTo(s) } }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
        ) {
            if (st.canSeek) {
                Transport("⏮") { scope.launch { app.playback.prev() } }
                Transport("−15") { scope.launch { app.playback.seekBy(-15) } }
            }
            Transport(if (st.paused) "▶" else "❚❚", big = true) { scope.launch { if (st.paused) app.playback.resume() else app.playback.pause() } }
            if (st.canSeek) {
                Transport("+30") { scope.launch { app.playback.seekBy(30) } }
                Transport("⏭") { scope.launch { app.playback.next() } }
            }
            Transport("■", color = Pawn.Amber) { scope.launch { app.playback.stop() } }
        }
    }
}

@Composable
private fun Scrubber(st: PlaybackState, onSeek: (Double) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = st.durationS.toFloat()
    val pos = dragging ?: st.positionS.toFloat().coerceIn(0f, dur)
    Column(Modifier.padding(top = 8.dp)) {
        HudSlider(value = pos, valueRange = 0f..dur, onValueChange = { dragging = it }, onDone = { dragging?.let { onSeek(it.toDouble()) }; dragging = null })
        Row(Modifier.fillMaxWidth()) {
            HudLabel(hudClock(pos.toDouble()), modifier = Modifier.weight(1f), style = HudType.micro)
            HudLabel("−" + hudClock((dur - pos).toDouble()), style = HudType.micro)
        }
    }
}

@Composable
private fun Transport(label: String, color: Color = Pawn.Cyan, big: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .size(if (big) 56.dp else 44.dp)
            .border(1.dp, color.copy(alpha = if (big) 0.9f else 0.4f), RoundedCornerShape(if (big) 28.dp else 6.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        HudText(label, color = color, style = if (big) HudType.display else HudType.lead)
    }
}

@Composable
private fun QueueRow(
    title: String, sub: String, seconds: Double?, current: Boolean, first: Boolean, last: Boolean,
    onPlay: () -> Unit, onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (current) Pawn.Cyan.copy(alpha = 0.08f) else Pawn.Panel, RoundedCornerShape(4.dp))
            .border(1.dp, if (current) Pawn.Cyan else Pawn.CyanDim.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
            .clickable(enabled = !current, onClick = onPlay)
            .padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HudText(if (current) "▶" else "·", color = Pawn.Cyan, modifier = Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            HudText(title.ifEmpty { "…" }, color = if (current) Pawn.Cyan else Pawn.Text, maxLines = 1)
            val line = listOfNotNull(sub.takeIf { it.isNotBlank() }, seconds?.takeIf { it > 0 }?.let(::hudClock)).joinToString(" · ")
            if (line.isNotBlank()) HudText(line, color = Pawn.Muted, maxLines = 1, style = HudType.small)
        }
        RowIcon("▲", enabled = !first, onClick = onUp)
        RowIcon("▼", enabled = !last, onClick = onDown)
        RowIcon("✕", color = Pawn.Fault, onClick = onRemove)
    }
}

@Composable
private fun HistoryRow(e: HistoryEntry, now: Boolean, loading: Boolean, onPlay: () -> Unit, onForget: (() -> Unit)?) {
    val accent = if (e.radio) Pawn.Amber else Pawn.Cyan
    Row(
        Modifier.fillMaxWidth()
            .background(if (now) accent.copy(alpha = 0.08f) else Pawn.Panel, RoundedCornerShape(4.dp))
            .border(1.dp, if (now) accent else Pawn.CyanDim.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
            .clickable(enabled = !loading, onClick = onPlay)
            .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(e.logo, e.title, accent, small = true)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            HudText(e.title.ifEmpty { e.id }, maxLines = 1)
            val hint = when {
                loading -> "starting…"
                now -> "playing now"
                e.radio -> e.artist.ifBlank { "radio" }
                e.durationS > 0 && e.positionS > 5 && e.positionS < e.durationS - 10 ->
                    "resume from ${hudClock(e.positionS)} / ${hudClock(e.durationS)}"
                else -> listOf(e.artist, e.collection).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "library" }
            }
            HudText(hint, color = if (loading) Pawn.Amber else Pawn.Muted, maxLines = 1, style = HudType.small)
            if (!e.radio && e.durationS > 0 && e.positionS > 0) {
                HudProgress(progress = { (e.positionS / e.durationS).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 3.dp, end = 8.dp).height(2.dp), color = Pawn.Cyan)
            }
        }
        if (onForget != null) RowIcon("✕", color = Pawn.Muted, onClick = onForget)
    }
}

@Composable
internal fun RowIcon(text: String, color: Color = Pawn.Cyan, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { HudText(text, color = color.copy(alpha = if (enabled) 1f else 0.25f)) }
}

/** A station logo when there is one, else the title's initials on a tinted tile. */
@Composable
private fun Artwork(url: String, title: String, accent: Color, small: Boolean = false) {
    val side = if (small) 40.dp else 72.dp
    val bmp by produceState<Bitmap?>(ArtCache.get(url), url) { if (value == null && url.isNotBlank()) value = ArtCache.load(url) }
    Box(
        Modifier.size(side).background(accent.copy(alpha = 0.12f), RoundedCornerShape(6.dp)).border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) {
            Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(side).padding(2.dp))
        } else {
            val initials = title.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "♪" }
            HudText(initials, color = accent, style = if (small) HudType.body else HudType.display)
        }
    }
}

/** Station logos: small, few, fetched once per process. */
private object ArtCache {
    private val cache = LruCache<String, Bitmap>(40)
    private val failed = mutableSetOf<String>()

    fun get(url: String): Bitmap? = if (url.isBlank()) null else cache.get(url)

    suspend fun load(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (url in failed) return@withContext null
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 5000; readTimeout = 8000 }
            try {
                conn.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()?.also { cache.put(url, it) } ?: run { failed += url; null }
    }
}
