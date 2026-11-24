package com.pawnai.assistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** Short synthesized cues played on the communication path (so AEC also removes them). */
object Earcons {
    private const val RATE = 24000

    /** Rising two-tone: "I'm listening". */
    fun listen() = play(tone(880.0, 70) + tone(1320.0, 90))
    /** Single higher blip: follow-up window open, no wake word needed. */
    fun followUp() = play(tone(1320.0, 60))
    /** Soft low tick, repeated while a slow answer is being prepared. */
    fun thinking() = play(tone(520.0, 40), gain = 0.5)
    /** Falling tone: session closed. */
    fun close() = play(tone(990.0, 60) + tone(660.0, 90))

    private fun tone(freq: Double, ms: Int): ShortArray {
        val n = RATE * ms / 1000
        val fade = RATE * 8 / 1000
        return ShortArray(n) { i ->
            val env = minOf(1.0, i / fade.toDouble(), (n - i) / fade.toDouble())
            (sin(2 * PI * freq * i / RATE) * env * 9000).toInt().toShort()
        }
    }

    private fun play(pcm: ShortArray, gain: Double = 1.0) {
        if (gain != 1.0) for (i in pcm.indices) pcm[i] = (pcm[i] * gain).toInt().toShort()
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        track.play()
        Thread.sleep(pcm.size * 1000L / RATE + 30)
        track.release()
    }
}
