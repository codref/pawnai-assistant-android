package com.pawnai.assistant.spike

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

object Pcm {
    /** Read a PCM16 WAV (any rate, mono or stereo) and return 16 kHz mono samples. */
    fun readWavAs16kMono(file: File): ShortArray {
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 16000
        var channels = 1
        var dataStart = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val len = bb.getInt(pos + 4)
            if (id == "fmt ") { channels = bb.getShort(pos + 10).toInt(); rate = bb.getInt(pos + 12) }
            if (id == "data") { dataStart = pos + 8; dataLen = minOf(len, bytes.size - dataStart); break }
            pos += 8 + len + (len and 1)
        }
        require(dataStart > 0) { "No data chunk in ${file.name}" }
        val frames = dataLen / 2 / channels
        val mono = ShortArray(frames) { i -> bb.getShort(dataStart + i * 2 * channels) }
        if (rate == 16000) return mono
        val outLen = (frames.toLong() * 16000 / rate).toInt()
        return ShortArray(outLen) { i ->
            val src = i.toDouble() * rate / 16000
            val a = src.toInt().coerceAtMost(frames - 1)
            val b = (a + 1).coerceAtMost(frames - 1)
            val f = src - a
            (mono[a] * (1 - f) + mono[b] * f).toInt().toShort()
        }
    }

    fun toBytes(samples: ShortArray, from: Int = 0, to: Int = samples.size): ByteArray {
        val bb = ByteBuffer.allocate((to - from) * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in from until to) bb.putShort(samples[i])
        return bb.array()
    }

    fun dbfs(buf: ShortArray, n: Int): Double {
        if (n == 0) return -120.0
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i] / 32768.0; sum += v * v }
        val rms = sqrt(sum / n)
        return if (rms <= 1e-6) -120.0 else 20 * log10(rms)
    }
}
