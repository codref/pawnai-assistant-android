package com.pawnai.assistant.spike

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Question: in Speaker mode, how much of our own TTS leaks back into the mic, per capture
 * configuration? Lower "echo rise" = better chance that barge-in ("stop!" while the assistant
 * talks) works without false triggers.
 */
class EchoProbe(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)

    private data class Config(val name: String, val source: Int, val communication: Boolean, val usage: Int)

    private val configs = listOf(
        Config("VOICE_RECOGNITION + assistant playback", MediaRecorder.AudioSource.VOICE_RECOGNITION, false, AudioAttributes.USAGE_ASSISTANT),
        Config("VOICE_COMMUNICATION + comm mode (AEC)", MediaRecorder.AudioSource.VOICE_COMMUNICATION, true, AudioAttributes.USAGE_VOICE_COMMUNICATION),
    )

    suspend fun run(tts: SuspendingTts) {
        SpikeLog.i("== Echo probe ==")
        SpikeLog.i("AEC available: ${AcousticEchoCanceler.isAvailable()}, NS available: ${NoiseSuppressor.isAvailable()}")
        tts.setLanguage(Locale.ITALIAN)
        for (c in configs) runCatching { measure(c, tts) }.onFailure { SpikeLog.i("${c.name}: failed ${it.message}") }
        tts.setAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build())
    }

    @SuppressLint("MissingPermission")
    private suspend fun measure(c: Config, tts: SuspendingTts) = coroutineScope {
        val prevMode = am.mode
        if (c.communication) {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { am.setCommunicationDevice(it) }
        }
        tts.setAttributes(
            AudioAttributes.Builder().setUsage(c.usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        )
        val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(c.source, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
        val aec = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
        val levels = mutableListOf<Pair<Long, Double>>()
        rec.startRecording()
        val t0 = System.nanoTime()
        val reader = async(Dispatchers.IO) {
            val buf = ShortArray(320)
            while (isActive) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) synchronized(levels) { levels += ((System.nanoTime() - t0) / 1_000_000) to Pcm.dbfs(buf, n) }
            }
        }
        delay(1500)
        val speakStart = (System.nanoTime() - t0) / 1_000_000
        tts.speak("Ciao, sono Pawn. Questa è una prova di cancellazione dell'eco mentre parlo dall'altoparlante del telefono.")
        val speakEnd = (System.nanoTime() - t0) / 1_000_000
        delay(300)
        reader.cancel()
        withContext(Dispatchers.IO) { rec.stop(); rec.release() }
        aec?.release()
        if (c.communication) { am.clearCommunicationDevice(); am.mode = prevMode }

        val snapshot = synchronized(levels) { levels.toList() }
        val baseline = snapshot.filter { it.first in 300 until speakStart }.map { it.second }
        val during = snapshot.filter { it.first in (speakStart + 300) until speakEnd }.map { it.second }
        fun median(l: List<Double>) = l.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
        fun p90(l: List<Double>) = l.sorted().let { if (it.isEmpty()) Double.NaN else it[(it.size * 9) / 10] }
        SpikeLog.i(
            "%s: baseline %.1f dBFS, during TTS median %.1f / p90 %.1f dBFS → echo rise %.1f dB (aec attached=%s, tts %d ms)".format(
                c.name, median(baseline), median(during), p90(during), median(during) - median(baseline), aec != null, speakEnd - speakStart,
            ),
        )
    }
}
