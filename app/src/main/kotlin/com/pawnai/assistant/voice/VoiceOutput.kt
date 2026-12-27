package com.pawnai.assistant.voice

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.pawnai.assistant.sdk.Lang
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What happened to one sentence: who spoke it, how long synthesis took, and who was skipped and why. */
data class Spoke(val engine: EngineId?, val synthMs: Long, val audioMs: Long, val skipped: List<String>) {
    override fun toString() = buildString {
        append(engine?.title ?: "nobody could speak")
        if (engine != null) append(" · ready in $synthMs ms for $audioMs ms of speech")
        skipped.forEach { append("\n  skipped ").append(it) }
    }
}

/**
 * Speaks sentences through the user's engine chain (see [VoiceSettings]): the first engine that can
 * speak a sentence does; one that is unavailable or fails is skipped for the next. Sentences are
 * synthesized as soon as they are queued, so the next one is usually ready when the current one ends.
 * All engines play through one AudioTrack with [attributes] (the call path in Speaker mode, so the
 * echo canceller still sees our voice and barge-in keeps working).
 */
class VoiceOutput(
    private val engines: VoiceEngines,
    private val settings: VoiceSettings,
    attributes: AudioAttributes,
) {
    /** Playback path; changing it takes effect from the next sentence. */
    @Volatile var attributes: AudioAttributes = attributes
        set(value) { if (value != field) { field = value; resetTrack = true } }
    /** Output to play to (the user's chosen headset); null = wherever the system routes [attributes]. */
    @Volatile var preferredDevice: AudioDeviceInfo? = null
        set(value) { if (value?.id != field?.id) { field = value; resetTrack = true } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private class Item(val done: CompletableDeferred<Unit>, val audio: Deferred<Pair<Audio, Spoke>?>) {
        /** System.nanoTime() when its audio started playing, or null if it never did. */
        val started = CompletableDeferred<Long?>()
        val spoke = CompletableDeferred<Spoke?>()
        fun drop() { done.complete(Unit); started.complete(null); spoke.complete(null) }
    }
    private val queue = Channel<Item>(Channel.UNLIMITED)
    private val marks = ArrayDeque<Pair<Long, CompletableDeferred<Unit>>>()
    @Volatile private var generation = 0
    private var track: AudioTrack? = null
    private var written = 0L
    @Volatile private var resetTrack = false
    private val player: Job = scope.launch(Dispatchers.IO) { play() }

    private val _last = MutableStateFlow<Spoke?>(null)
    val last: StateFlow<Spoke?> = _last

    /** Queue [text]; the handle completes once it has been heard (or skipped, or [stop]ped). */
    fun enqueue(text: String, lang: Lang, only: EngineId? = null): CompletableDeferred<Unit> {
        // One sentence at a time: the first is heard while the rest are still being synthesized.
        val items = sentences(text).map { enqueueOne(it, lang, only) }
        return items.lastOrNull()?.done ?: CompletableDeferred(Unit)
    }

    private fun sentences(text: String) = text.split(SENTENCE).map { it.trim() }.filter { it.isNotEmpty() }

    private fun enqueueOne(text: String, lang: Lang, only: EngineId?): Item {
        val audio = scope.async { render(text, lang, only) }
        return Item(CompletableDeferred(), audio).also { queue.trySend(it) }
    }

    /**
     * Speak [text] as a test and wait for it: through [only] (ignoring order and on/off), or through
     * the chain when null. Returns a summary: time to first words, and who spoke each sentence.
     */
    suspend fun test(text: String, lang: Lang, only: EngineId?): String {
        val t0 = System.nanoTime()
        val items = sentences(text).map { enqueueOne(it, lang, only) }
        if (items.isEmpty()) return "nothing to say"
        val first = items.firstNotNullOfOrNull { it.started.await() }
        val spokes = items.map { it.spoke.await() }
        items.last().done.await()
        return buildString {
            append(if (first != null) "first words after ${(first - t0) / 1_000_000} ms" else "nothing played")
            spokes.forEachIndexed { i, s ->
                append("\n").append(i + 1).append(". ")
                append(s?.toString() ?: "dropped")
            }
        }
    }

    /** Warm the engines the chain will reach first, so the first reply is not a cold start. */
    fun prewarm(lang: Lang) {
        val c = settings.current
        for (id in c.chain) {
            val e = engines.get(id)
            if (e.unavailable(lang) != null) continue
            scope.launch { runCatching { e.prewarm(lang, c.of(id)) } }
            if (id == EngineId.GOOGLE) break // instant and reliable: nothing behind it will be needed
        }
    }

    private suspend fun render(text: String, lang: Lang, only: EngineId?): Pair<Audio, Spoke>? {
        val c = settings.current
        val skipped = mutableListOf<String>()
        for (id in only?.let { listOf(it) } ?: c.chain) {
            val e = engines.get(id)
            e.unavailable(lang)?.let { skipped += "${id.title}: $it"; continue }
            val t0 = System.nanoTime()
            try {
                val a = e.synthesize(text, lang, c.of(id))
                return a to Spoke(id, (System.nanoTime() - t0) / 1_000_000, a.millis, skipped)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Log.w(TAG, "${id.title} failed: $ex")
                skipped += "${id.title}: ${ex.message ?: ex.javaClass.simpleName}"
            }
        }
        _last.value = Spoke(null, 0, 0, skipped)
        Log.w(TAG, "no engine could speak: $skipped")
        return null
    }

    private suspend fun play() {
        while (true) {
            // Nothing queued: finish reporting what is still playing, then sleep until the next sentence.
            val item = queue.tryReceive().getOrNull() ?: run { awaitMarks(); queue.receive() }
            val gen = generation
            val r = runCatching { item.audio.await() }.getOrNull()
            if (gen != generation || r == null) {
                item.spoke.complete(if (r == null) _last.value else null)
                item.drop(); continue
            }
            val (audio, spoke) = r
            _last.value = spoke
            item.spoke.complete(spoke)
            Log.i(TAG, spoke.toString())
            val t = trackFor(audio.rate)
            // when this sentence becomes audible: everything already written plays first
            val ahead = written - (t.playbackHeadPosition.toLong() and 0xffffffffL)
            item.started.complete(System.nanoTime() + maxOf(0L, ahead) * 1_000_000_000L / audio.rate)
            val chunk = audio.rate / 20
            var i = 0
            while (i < audio.pcm.size && gen == generation) {
                val n = minOf(chunk, audio.pcm.size - i)
                t.write(audio.pcm, i, n, AudioTrack.WRITE_BLOCKING)
                written += n; i += n
                markAudible(t, audio.rate)
            }
            if (gen != generation) { item.drop(); continue }
            synchronized(marks) { marks.addLast(written to item.done) }
            completeHeard(t)
        }
    }

    /** Wait until everything written has been heard, completing handles along the way. */
    private suspend fun awaitMarks() {
        while (scope.isActive) {
            val t = track ?: break
            completeHeard(t)
            if (synchronized(marks) { marks.isEmpty() }) break
            delay(20)
        }
    }

    /** Everything written so far is still to be heard: push [audibleUntil] past it. */
    private fun markAudible(t: AudioTrack, rate: Int) {
        val ahead = maxOf(0L, written - (t.playbackHeadPosition.toLong() and 0xffffffffL))
        val until = System.nanoTime() + ahead * 1_000_000_000L / rate + AUDIBLE_TAIL_NS
        audibleUntil.accumulateAndGet(until) { a, b -> if (b - a > 0) b else a }
    }

    private fun completeHeard(t: AudioTrack) {
        val head = t.playbackHeadPosition.toLong() and 0xffffffffL
        synchronized(marks) {
            while (marks.isNotEmpty() && marks.first().first <= head) marks.removeFirst().second.complete(Unit)
        }
    }

    private suspend fun trackFor(rate: Int): AudioTrack {
        if (resetTrack) { resetTrack = false; track?.release(); track = null }
        track?.let { if (it.sampleRate == rate) return it }
        awaitMarks()
        track?.release()
        written = 0
        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT), rate * 4 / 5))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { t -> preferredDevice?.let { t.setPreferredDevice(it) }; t.play(); track = t }
    }

    /** Silence now and drop everything queued. */
    fun stop() {
        generation++
        while (true) {
            val item = queue.tryReceive().getOrNull() ?: break
            item.audio.cancel(); item.drop()
        }
        // Silence at once; the player swaps in a fresh track (and position count) for the next sentence.
        track?.let { t -> runCatching { t.pause(); t.flush() } }
        resetTrack = true
        synchronized(marks) { while (marks.isNotEmpty()) marks.removeFirst().second.complete(Unit) }
    }

    fun shutdown() {
        stop()
        player.cancel()
        scope.cancel()
        track?.release(); track = null
    }

    companion object {
        private const val TAG = "PawnVoice"
        /** Room echo after the last sample. */
        private const val AUDIBLE_TAIL_NS = 500_000_000L
        private val audibleUntil = AtomicLong(System.nanoTime())

        /** True while any [VoiceOutput] in the app is (or is about to be) heard, plus a short tail. */
        fun audible(): Boolean = System.nanoTime() - audibleUntil.get() < 0
        private val SENTENCE = Regex("(?<=[.!?…;])\\s+")
    }
}
