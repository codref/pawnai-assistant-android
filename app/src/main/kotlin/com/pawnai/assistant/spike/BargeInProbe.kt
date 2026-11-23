package com.pawnai.assistant.spike

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Question: in Speaker mode, does a real voice get through while the assistant is talking, and
 * does the assistant's own voice stay out? Live mic → our AudioRecord → pipe → on-device
 * recognizer, under two capture configurations. Each configuration runs:
 *  - quiet round: user says "che ore sono" after the beep (does the capture path hurt a normal voice?)
 *  - barge-in round: the phone talks for ~12 s, the user says "basta" over it; we stop TTS on the keyword.
 * WAVs are saved to the app's external files dir for offline inspection.
 */
class BargeInProbe(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val outDir = context.getExternalFilesDir("bargein")!!.apply { mkdirs() }

    private data class Config(val key: String, val name: String, val source: Int, val communication: Boolean, val usage: Int)

    private val configs = listOf(
        Config("recog", "VOICE_RECOGNITION", MediaRecorder.AudioSource.VOICE_RECOGNITION, false, AudioAttributes.USAGE_ASSISTANT),
        Config("comm", "VOICE_COMMUNICATION + AEC", MediaRecorder.AudioSource.VOICE_COMMUNICATION, true, AudioAttributes.USAGE_VOICE_COMMUNICATION),
    )

    private val stopWords = Regex("\\b(basta|stop|ferma|fermati)\\b", RegexOption.IGNORE_CASE)
    private val longText = "Adesso ti racconto qualcosa di lungo, così puoi interrompermi quando vuoi. " +
        "Il porto di Genova è uno dei più antichi del Mediterraneo, e nel corso dei secoli ha visto passare " +
        "mercanti, esploratori e navi di ogni tipo. Le sue banchine raccontano storie di viaggi lontani."

    suspend fun run(tts: SuspendingTts) {
        SpikeLog.i("== Barge-in probe ==")
        SpikeLog.i("WAVs → ${outDir.absolutePath}")
        tts.setLanguage(Locale.ITALIAN)
        for (c in configs) {
            runCatching { quietRound(c, tts) }.onFailure { SpikeLog.i("${c.name} quiet: failed $it") }
            runCatching { bargeInRound(c, tts) }.onFailure { SpikeLog.i("${c.name} barge-in: failed $it") }
        }
        restore(tts)
    }

    private suspend fun announce(tts: SuspendingTts, text: String) {
        restore(tts)
        tts.speak(text)
        delay(300)
    }

    private fun restore(tts: SuspendingTts) {
        am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
        tts.setAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build())
    }

    private fun enter(c: Config, tts: SuspendingTts) {
        if (c.communication) {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { am.setCommunicationDevice(it) }
        }
        tts.setAttributes(AudioAttributes.Builder().setUsage(c.usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    }

    private suspend fun quietRound(c: Config, tts: SuspendingTts) {
        announce(tts, "Prova ${if (c.communication) "due" else "uno"}. Dopo il bip, di' che ore sono.")
        enter(c, tts)
        beep()
        val cap = Capture(c)
        val r = cap.listen(durationMs = 4500) { _, _ -> false }
        cap.save("${c.key}_quiet")
        SpikeLog.i(
            "${c.name} QUIET: heard \"${r.transcript}\" | noise %.1f dBFS, voice peak %.1f dBFS → SNR %.1f dB".format(
                r.noiseDb, r.peakDb, r.peakDb - r.noiseDb,
            ),
        )
    }

    private suspend fun bargeInRound(c: Config, tts: SuspendingTts) = coroutineScope {
        announce(tts, "Ora parlerò a lungo. Interrompimi dicendo basta, a voce normale.")
        enter(c, tts)
        val cap = Capture(c)
        var speaking = tts.speakAsync(longText)
        val ttsStart = System.nanoTime()
        var stopAt = -1L
        val r = cap.listen(durationMs = 16000) { partial, _ ->
            if (stopAt < 0 && stopWords.containsMatchIn(partial)) {
                stopAt = System.nanoTime()
                tts.stop()
                true
            } else false
        }
        withTimeoutOrNull(500) { speaking.await() }
        cap.save("${c.key}_bargein")
        val ttsHeard = r.allText.lowercase().let { t -> listOf("genova", "porto", "mediterraneo", "racconto", "banchine").filter { it in t } }
        SpikeLog.i(
            "${c.name} BARGE-IN: ${if (stopAt > 0) "stopped TTS %.1f s after it started".format((stopAt - ttsStart) / 1e9) else "NOT stopped"}" +
                " | recognizer heard: \"${r.allText.take(160)}\" | TTS words leaked into STT: $ttsHeard",
        )
    }

    private fun beep() {
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 90).apply { startTone(ToneGenerator.TONE_PROP_BEEP, 180) } }
        Thread.sleep(250)
    }

    private data class ListenResult(val transcript: String, val allText: String, val noiseDb: Double, val peakDb: Double)

    /** Live capture feeding consecutive recognizer sessions (the recognizer may endpoint early). */
    private inner class Capture(private val c: Config) {
        private val pcm = ByteArrayOutputStream()
        @Volatile private var sink: FileOutputStream? = null

        @SuppressLint("MissingPermission")
        suspend fun listen(durationMs: Long, onPartial: (String, Boolean) -> Boolean): ListenResult = coroutineScope {
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(c.source, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
            val aec = if (c.communication && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
            val levels = mutableListOf<Double>()
            rec.startRecording()
            val reader = async(Dispatchers.IO) {
                val buf = ShortArray(320)
                while (isActive) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    val bytes = Pcm.toBytes(buf, 0, n)
                    pcm.write(bytes)
                    synchronized(levels) { levels += Pcm.dbfs(buf, n) }
                    runCatching { sink?.write(bytes) }
                }
            }
            val texts = mutableListOf<String>()
            var stop = false
            val deadline = System.nanoTime() + durationMs * 1_000_000
            while (!stop && System.nanoTime() < deadline) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000
                val (text, hit) = withContext(Dispatchers.Main) { session(remaining, onPartial) }
                if (text.isNotBlank()) texts += text
                stop = hit
            }
            reader.cancel()
            withContext(Dispatchers.IO) { rec.stop(); rec.release() }
            aec?.release()
            val l = synchronized(levels) { levels.sorted() }
            val noise = if (l.isEmpty()) -120.0 else l[l.size / 10]
            val peak = if (l.isEmpty()) -120.0 else l[(l.size * 98) / 100]
            ListenResult(texts.firstOrNull().orEmpty(), texts.joinToString(" | "), noise, peak)
        }

        /** One recognizer session; returns its best text and whether [onPartial] asked to stop. */
        private suspend fun session(maxMs: Long, onPartial: (String, Boolean) -> Boolean): Pair<String, Boolean> {
            val (read, write) = ParcelFileDescriptor.createPipe()
            val out = FileOutputStream(write.fileDescriptor)
            sink = out
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            var last = ""
            var hit = false
            val done = CompletableDeferred<Unit>()
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, p: Bundle?) {}
                override fun onPartialResults(b: Bundle) {
                    val t = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (t.isNotBlank()) last = t
                    if (!hit && onPartial(t, false)) { hit = true; done.complete(Unit) }
                }
                override fun onResults(b: Bundle) {
                    val t = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull { it.isNotBlank() }
                    if (t != null) last = t
                    if (!hit && onPartial(last, true)) hit = true
                    done.complete(Unit)
                }
                override fun onError(e: Int) { done.complete(Unit) }
            })
            r.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000),
            )
            withTimeoutOrNull(maxMs) { done.await() }
            sink = null
            runCatching { out.close() }
            delay(400) // let a final result arrive after EOF
            r.destroy()
            runCatching { read.close() }
            return last to hit
        }

        fun save(name: String) {
            val data = pcm.toByteArray()
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(data.size)
            }.array()
            File(outDir, "$name.wav").writeBytes(header + data)
        }
    }
}
