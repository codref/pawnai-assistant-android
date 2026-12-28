package com.pawnai.assistant.testkit

import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.sdk.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** In-memory [PlaybackControl]: records what skills asked for, with one shared player like the app's. */
class FakePlayback : PlaybackControl {
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state
    val queue = mutableListOf<Track>()
    var radioUrls: List<String> = emptyList()
    val seeks = mutableListOf<Int>()

    override suspend fun playQueue(tracks: List<Track>, append: Boolean) {
        if (!append || _state.value.source != PlaybackSource.MEDIA) queue.clear()
        queue += tracks
        val cur = queue.getOrNull(if (append) _state.value.index else 0) ?: return
        _state.value = PlaybackState(PlaybackSource.MEDIA, cur.title, cur.artist, cur.collection, index = queue.indexOf(cur), total = queue.size, queue = queue.toList())
    }

    override suspend fun playRadio(stationId: String, name: String, urls: List<String>, nowPlaying: String, logo: String, subtext: String) {
        queue.clear()
        radioUrls = urls
        _state.value = PlaybackState(PlaybackSource.RADIO, name, stationId = stationId, nowPlaying = nowPlaying, logo = logo, subtext = subtext)
    }

    override suspend fun skipTo(index: Int) {
        val t = queue.getOrNull(index) ?: return
        _state.value = _state.value.copy(index = index, title = t.title, artist = t.artist, collection = t.collection)
    }

    override suspend fun removeAt(index: Int) {
        if (index !in queue.indices) return
        queue.removeAt(index)
        if (queue.isEmpty()) { stop(); return }
        val cur = _state.value.index.let { if (index < it) it - 1 else it }.coerceAtMost(queue.size - 1)
        val t = queue[cur]
        _state.value = _state.value.copy(index = cur, total = queue.size, queue = queue.toList(), title = t.title, artist = t.artist, collection = t.collection)
    }

    override suspend fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val cur = queue[_state.value.index]
        queue.add(to, queue.removeAt(from))
        _state.value = _state.value.copy(index = queue.indexOf(cur), queue = queue.toList())
    }

    override suspend fun playNext(tracks: List<Track>) {
        if (_state.value.source != PlaybackSource.MEDIA) { playQueue(tracks, append = false); return }
        queue.addAll(_state.value.index + 1, tracks)
        _state.value = _state.value.copy(total = queue.size, queue = queue.toList())
    }

    override suspend fun pause() { _state.value = _state.value.copy(paused = true) }
    override suspend fun resume() { _state.value = _state.value.copy(paused = false) }

    override suspend fun next(): Boolean {
        val i = _state.value.index + 1
        val t = queue.getOrNull(i) ?: run { stop(); return false }
        _state.value = _state.value.copy(index = i, title = t.title, artist = t.artist)
        return true
    }

    override suspend fun prev() {
        val i = (_state.value.index - 1).coerceAtLeast(0)
        queue.getOrNull(i)?.let { _state.value = _state.value.copy(index = i, title = it.title, artist = it.artist) }
    }

    override suspend fun seekBy(seconds: Int) { seeks += seconds }
    override suspend fun seekTo(seconds: Double) { _state.value = _state.value.copy(positionS = seconds) }

    val likes = mutableSetOf<String>()
    /** Minutes, or -1 = at the end of the track, -2 = of the chapter; null = no timer. */
    var sleep: Int? = null
    /** What another device plays, for [playHere]. */
    var elsewhere: List<Track> = emptyList()

    override suspend fun setShuffle(on: Boolean) { _state.value = _state.value.copy(shuffle = on) }
    override suspend fun setRepeat(mode: RepeatMode) { _state.value = _state.value.copy(repeat = mode) }
    override suspend fun setSpeed(speed: Float) { _state.value = _state.value.copy(speed = speed) }
    override suspend fun sleepIn(minutes: Int) { sleep = minutes.takeIf { it > 0 } }
    override suspend fun sleepAtEnd(chapter: Boolean) { sleep = if (chapter) -2 else -1 }
    override suspend fun like(on: Boolean): Boolean {
        val id = queue.getOrNull(_state.value.index)?.itemId ?: return false
        if (on) likes += id else likes -= id
        return true
    }
    override suspend fun playHere(): Boolean {
        if (elsewhere.isEmpty()) return false
        playQueue(elsewhere)
        return true
    }

    override suspend fun stop() {
        queue.clear(); radioUrls = emptyList()
        _state.value = PlaybackState()
    }

    /** A test helper: what the stream says is on now (ICY metadata). */
    fun nowPlaying(text: String) { _state.value = _state.value.copy(nowPlaying = text) }
}
