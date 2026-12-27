package com.pawnai.assistant.playback

import android.util.Log
import com.pawnai.assistant.bridge.DeviceSession
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.player.QueueState
import com.pawnai.assistant.player.QueueWire
import com.pawnai.assistant.sdk.HttpAnswer
import com.pawnai.assistant.sdk.Sse
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where this phone stands with the queue the user's devices share. */
enum class QueueLink {
    /** Not registered with pawn-server, or the server is from before the shared queue: this phone's own queue. */
    ALONE,
    /** Not listening just now (the app is away and nothing plays), or no connection yet. */
    IDLE,
    ONLINE,
    OFFLINE,
}

/** The server's side of the queue: listens for changes and sends ours. Knows nothing of the player. */
class SharedQueue(
    private val device: DeviceSession,
    private val scope: CoroutineScope,
    /** Each state as it comes, on the main thread; [fresh] = the first after connecting. */
    private val onState: (state: QueueState, fresh: Boolean) -> Unit,
) {
    private val _link = MutableStateFlow(if (device.linked) QueueLink.IDLE else QueueLink.ALONE)
    val link: StateFlow<QueueLink> = _link.asStateFlow()
    private var stream: Job? = null
    private var aloneSince = 0L

    /** Edits can be sent (or at least tried). */
    val shared: Boolean get() = device.linked && _link.value != QueueLink.ALONE

    /** Listen while [on]: while someone looks at the app or this phone plays. */
    fun follow(on: Boolean) {
        if (!on) {
            stream?.cancel(); stream = null
            if (_link.value == QueueLink.ONLINE) _link.value = QueueLink.IDLE
            return
        }
        if (stream?.isActive == true) return
        if (!device.linked) { _link.value = QueueLink.ALONE; return }
        // The server may have been updated since it said it has no such thing.
        if (_link.value == QueueLink.ALONE && System.currentTimeMillis() - aloneSince < RETRY_ALONE_MS) return
        stream = scope.launch(Dispatchers.IO) { listen() }
    }

    private suspend fun listen() = coroutineScope {
        var wait = RETRY_MS
        while (isActive) {
            val open = AtomicReference<HttpAnswer?>()
            // A blocked read ends only when the connection does.
            val closer = launch { try { awaitCancellation() } finally { open.get()?.abort() } }
            try {
                val answer = device.stream("/player/stream", STREAM_READ_MS).also(open::set)
                ensureActive()
                var fresh = true
                for ((event, data) in Sse.events(answer.reader)) {
                    if (event != "state") continue
                    val state = QueueWire.state(data)
                    val first = fresh
                    fresh = false
                    wait = RETRY_MS
                    withContext(Dispatchers.Main) { _link.value = QueueLink.ONLINE; onState(state, first) }
                }
            } catch (e: IOException) {
                ensureActive()
                Log.i(TAG, "queue stream: ${e.message}")
                if (refusedForGood(e)) return@coroutineScope
            } finally {
                closer.cancel()
                open.get()?.close()
            }
            offline()
            delay(wait)
            wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
        }
    }

    /** No such route, or this phone is no longer known: play from our own queue. */
    private fun refusedForGood(e: IOException): Boolean {
        if ((e as? PhoneBridgeException)?.deviceGone != true) return false
        aloneSince = System.currentTimeMillis()
        _link.value = QueueLink.ALONE
        return true
    }

    private fun offline() { if (_link.value != QueueLink.ALONE) _link.value = QueueLink.OFFLINE }

    /** Trying to get back: asking anything else is a waste of time. */
    val cutOff: Boolean get() = _link.value == QueueLink.OFFLINE && stream?.isActive == true

    /** A request found the server gone before the stream noticed: connect again, and hear the state afresh. */
    fun lost() {
        offline()
        if (stream?.isActive != true) return
        stream?.cancel()
        stream = scope.launch(Dispatchers.IO) { delay(RETRY_MS); listen() }
    }

    suspend fun fetch(): QueueState = answer(device.get("/player"))
    suspend fun edit(body: JsonObject): QueueState = answer(device.post("/player/queue", body))
    suspend fun claim(play: Boolean): QueueState = answer(device.post("/player/claim", buildJsonObject { put("play", play) }))
    suspend fun control(op: String, key: String = "", seconds: String = ""): QueueState =
        answer(device.post("/player/control", buildJsonObject { put("op", op); put("key", key); put("seconds", seconds) }))

    /** False when another device has taken the queue meanwhile. */
    suspend fun report(key: String, positionS: Double, playing: Boolean, finished: Boolean): Boolean {
        val o = device.post("/player/report", buildJsonObject {
            put("key", key); put("position_s", positionS.coerceAtLeast(0.0)); put("playing", playing); put("finished", finished)
        })
        return o["accepted"]?.toString() != "false"
    }

    private fun answer(o: JsonObject): QueueState = QueueWire.state(o)


    private companion object {
        const val TAG = "PawnQueue"
        /** The server says something at least every 10 s. */
        const val STREAM_READ_MS = 35_000
        const val RETRY_MS = 2_000L
        const val RETRY_MAX_MS = 20_000L
        const val RETRY_ALONE_MS = 10 * 60_000L
    }
}
