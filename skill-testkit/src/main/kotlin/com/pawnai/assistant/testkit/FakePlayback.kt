package com.pawnai.assistant.testkit

import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.PlaybackState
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
        _state.value = PlaybackState(PlaybackSource.MEDIA, cur.title, cur.artist, cur.collection, index = queue.indexOf(cur), total = queue.size)
    }

    override suspend fun playRadio(stationId: String, name: String, urls: List<String>, nowPlaying: String) {
        queue.clear()
        radioUrls = urls
        _state.value = PlaybackState(PlaybackSource.RADIO, name, stationId = stationId, nowPlaying = nowPlaying)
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

    override suspend fun stop() {
        queue.clear(); radioUrls = emptyList()
        _state.value = PlaybackState()
    }

    /** A test helper: what the stream says is on now (ICY metadata). */
    fun nowPlaying(text: String) { _state.value = _state.value.copy(nowPlaying = text) }
}
