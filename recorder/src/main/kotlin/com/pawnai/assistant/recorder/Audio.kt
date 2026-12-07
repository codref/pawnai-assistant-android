package com.pawnai.assistant.recorder

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/** Writes 16-bit mono PCM to [file] (FLAC on the phone, WAV anywhere). */
fun interface ChunkEncoder {
    fun encode(file: File, sampleRate: Int, pcm: ShortArray)
}

/** Plain RIFF/WAVE, 16-bit mono. */
object WavEncoder : ChunkEncoder {
    override fun encode(file: File, sampleRate: Int, pcm: ShortArray) {
        file.parentFile?.mkdirs()
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { pcm.forEach { putShort(it) } }.array()
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + data.size); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1); h.putInt(sampleRate)
            h.putInt(sampleRate * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(data.size)
            raf.write(h.array()); raf.write(data)
        }
    }
}

/** dBFS of a frame (−90 for silence), for the level meter. */
fun levelDb(frame: ShortArray): Float {
    if (frame.isEmpty()) return -90f
    var sum = 0.0
    for (s in frame) sum += s.toDouble() * s
    val rms = sqrt(sum / frame.size) / 32768.0
    return if (rms <= 1e-5) -90f else (20 * log10(rms)).toFloat()
}
