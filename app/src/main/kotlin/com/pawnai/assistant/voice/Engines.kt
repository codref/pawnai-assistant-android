package com.pawnai.assistant.voice

import android.content.Context
import android.os.Bundle
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.settings.ServerSettings
import com.pawnai.assistant.speech.tts.KokoroTts
import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Mono float PCM, ready for an AudioTrack. */
class Audio(val rate: Int, val pcm: FloatArray) {
    val millis: Long get() = pcm.size * 1000L / rate
}

/** One way of turning a sentence into audio. */
interface Engine {
    val id: EngineId
    /** Why this engine cannot speak [lang] right now, or null when it can. Must be cheap. */
    fun unavailable(lang: Lang): String?
    suspend fun synthesize(text: String, lang: Lang, v: EngineVoice): Audio
    /** Get ready to answer quickly (load a model, wake the server). */
    suspend fun prewarm(lang: Lang, v: EngineVoice) {}
}

/** Kokoro on pawn-server (`POST /v1/audio/speech`). Skipped for a while after a failure. */
class ServerEngine(private val server: ServerSettings) : Engine {
    override val id = EngineId.SERVER
    @Volatile private var downUntil = 0L
    @Volatile private var downReason = ""
    @Volatile private var downUrl = ""
    /** Kokoro on the server fails (HTTP 500) on concurrent requests: one sentence at a time. */
    private val serial = Mutex()

    override fun unavailable(lang: Lang): String? = when {
        !server.configured -> "no server configured"
        System.currentTimeMillis() < downUntil && downUrl == server.url ->
            "$downReason; retrying in ${(downUntil - System.currentTimeMillis()) / 1000 + 1} s"
        else -> null
    }

    override suspend fun synthesize(text: String, lang: Lang, v: EngineVoice): Audio = serial.withLock {
        // A server-side hiccup gets one retry before the sentence falls to another voice mid-reply.
        try { request(text, lang, v, READ_TIMEOUT_MS) }
        catch (e: ServerError) {
            try { request(text, lang, v, READ_TIMEOUT_MS) }
            catch (again: ServerError) { markDown("server error (${again.message})", 20_000); throw again }
        }
    }

    private class ServerError(code: Int) : Exception("HTTP $code")

    /** The server unloads Kokoro when idle and the first call takes ~12 s: pay that before the user waits. */
    override suspend fun prewarm(lang: Lang, v: EngineVoice) {
        if (unavailable(lang) == null) runCatching { serial.withLock { request("Ok.", lang, v, 30_000) } }
    }

    private suspend fun request(text: String, lang: Lang, v: EngineVoice, readTimeout: Int): Audio = runInterruptible(Dispatchers.IO) {
        try {
            val conn = URL(server.url.trimEnd('/') + "/v1/audio/speech").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = readTimeout
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (server.token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer ${server.token}")
            val body = JSONObject().put("model", "kokoro").put("input", text).put("language", lang.code)
                .put("response_format", "wav").put("speed", v.speed.toDouble())
            // The chosen voice is an Italian/English one: other languages get the server's default voice for them.
            if (lang == Lang.IT || lang == Lang.EN) v.voice?.let { body.put("voice", it) }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode != 200) throw ServerError(conn.responseCode)
            Wav.parse(conn.inputStream.use { it.readBytes() })
        } catch (e: ServerError) {
            throw e // the caller retries once; only mark the server down if that fails too
        } catch (e: Exception) {
            val connect = e is ConnectException || e is NoRouteToHostException ||
                e is UnknownHostException || (e is SocketTimeoutException && "connect" in (e.message ?: ""))
            markDown(if (connect) "server unreachable" else "server too slow or failing (${e.javaClass.simpleName})", if (connect) 60_000 else 20_000)
            throw e
        }
    }

    private fun markDown(reason: String, forMs: Long) {
        downReason = reason
        downUrl = server.url
        downUntil = System.currentTimeMillis() + forMs
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 1_500
        const val READ_TIMEOUT_MS = 5_000
    }
}

/** Android TextToSpeech rendered to a file, so every engine plays through the same player. */
class GoogleEngine(context: Context) : Engine {
    override val id = EngineId.GOOGLE
    private val ready = CompletableDeferred<Boolean>()
    private val tts = TextToSpeech(context.applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val lock = Mutex()
    private val dir = File(context.cacheDir, "tts").apply { mkdirs() }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { pending.remove(id)?.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) { pending.remove(id)?.completeExceptionally(IllegalStateException("TTS error")) }
            override fun onError(id: String, code: Int) { pending.remove(id)?.completeExceptionally(IllegalStateException("TTS error $code")) }
        })
    }

    override fun unavailable(lang: Lang): String? =
        if (ready.isCompleted && !ready.getCompletedOrNull()) "Android text-to-speech failed to start" else null

    private fun CompletableDeferred<Boolean>.getCompletedOrNull(): Boolean = runCatching { getCompleted() }.getOrDefault(false)

    suspend fun voices(): Set<Voice> = if (withTimeout(5_000) { ready.await() }) tts.voices.orEmpty() else emptySet()

    override suspend fun synthesize(text: String, lang: Lang, v: EngineVoice): Audio {
        check(withTimeout(5_000) { ready.await() }) { "Android TTS not ready" }
        return lock.withLock {
            val wanted = when (lang) { Lang.IT -> v.voice; Lang.EN -> v.voiceEn; else -> null }
            val voice = wanted?.let { n -> tts.voices?.firstOrNull { it.name == n } }
            if (voice != null) tts.voice = voice else tts.language = Locale.forLanguageTag(lang.tag)
            tts.setSpeechRate(v.speed)
            tts.setPitch(v.pitch)
            val id = UUID.randomUUID().toString()
            val out = File(dir, "$id.wav")
            val done = CompletableDeferred<Unit>().also { pending[id] = it }
            try {
                if (tts.synthesizeToFile(text, Bundle(), out, id) != TextToSpeech.SUCCESS) error("synthesizeToFile refused")
                withTimeout(15_000) { done.await() }
                Wav.parse(out.readBytes())
            } finally {
                pending.remove(id)
                out.delete()
            }
        }
    }

    fun shutdown() = tts.shutdown()
}

/** Kokoro on the phone (sherpa-onnx, espeak-ng phonemes). Italian only: English needs a second model load. */
class KokoroEngine(private val context: Context) : Engine {
    override val id = EngineId.KOKORO
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY); r.run() }, "kokoro")
    }.asCoroutineDispatcher()
    @Volatile private var model: KokoroTts? = null

    override fun unavailable(lang: Lang): String? = when {
        !KokoroTts.available(context) -> "model not installed (scripts/fetch-voice.sh)"
        lang != Lang.IT -> "Italian only on this phone"
        else -> null
    }

    private fun loaded(): KokoroTts = model ?: KokoroTts.load(context, "it", threads = 4).also {
        model = it
        Log.i("PawnVoice", "Kokoro loaded")
    }

    override suspend fun synthesize(text: String, lang: Lang, v: EngineVoice): Audio = withContext(thread) {
        val m = loaded()
        Audio(m.sampleRate, m.generateAll(text, VoiceCatalog.kokoroSpeaker(v.voice), v.speed))
    }

    override suspend fun prewarm(lang: Lang, v: EngineVoice) {
        if (unavailable(lang) == null) withContext(thread) { loaded() }
    }

    fun release() { model?.release(); model = null }
}

/** The shared engines (one model / one TTS instance for the whole app). */
class VoiceEngines(context: Context, server: ServerSettings) {
    val server = ServerEngine(server)
    val google = GoogleEngine(context)
    val kokoro = KokoroEngine(context)
    fun get(id: EngineId): Engine = when (id) {
        EngineId.SERVER -> server
        EngineId.GOOGLE -> google
        EngineId.KOKORO -> kokoro
    }
}

/** Minimal RIFF/WAV reader: PCM16 or float32, any channel count, downmixed to mono float. */
object Wav {
    fun parse(bytes: ByteArray): Audio {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 12 && String(bytes, 0, 4) == "RIFF") { "not a WAV" }
        var pos = 12
        var fmt = 1; var ch = 1; var rate = 16000; var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            var size = b.getInt(pos + 4)
            if (size < 0 || pos + 8 + size > bytes.size) size = bytes.size - pos - 8 // streamed WAVs
            if (id == "fmt ") {
                fmt = b.getShort(pos + 8).toInt(); ch = b.getShort(pos + 10).toInt()
                rate = b.getInt(pos + 12); bits = b.getShort(pos + 22).toInt()
            } else if (id == "data") {
                val frameBytes = ch * bits / 8
                val out = FloatArray(size / frameBytes)
                for (i in out.indices) {
                    var acc = 0f
                    for (c in 0 until ch) {
                        val o = pos + 8 + i * frameBytes + c * bits / 8
                        acc += if (fmt == 3 && bits == 32) b.getFloat(o) else b.getShort(o) / 32768f
                    }
                    out[i] = acc / ch
                }
                return Audio(rate, out)
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}
