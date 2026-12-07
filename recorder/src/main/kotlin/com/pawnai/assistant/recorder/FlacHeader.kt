package com.pawnai.assistant.recorder

import java.io.File
import java.io.RandomAccessFile

/**
 * Fix-ups on a FLAC file's STREAMINFO block.
 *
 * Android's `audio/flac` MediaCodec writes STREAMINFO before it has seen the audio, so "total samples" is
 * 0 ("unknown"). libsndfile (python-soundfile, used by the transcription server) then reports a huge frame
 * count and `sf.read` fails with "array is too big". libFLAC, which pawnai-recorder used, rewrites the
 * header at the end; this does the same for the codec's output.
 */
object FlacHeader {
    /** `fLaC` + metadata block header (4 bytes) + 10 bytes of block sizes / frame sizes. */
    private const val PACKED_FIELD = 4 + 4 + 10
    private const val TOTAL_BITS = 36

    /** Total samples (per channel) STREAMINFO declares, or null when [file] is not a FLAC file. */
    fun totalSamples(file: File): Long? = RandomAccessFile(file, "r").use { f ->
        packed(f)?.let { it and ((1L shl TOTAL_BITS) - 1) }
    }

    /** Write [samples] into STREAMINFO's total-samples field. Returns false when [file] is not a FLAC file. */
    fun setTotalSamples(file: File, samples: Long): Boolean {
        require(samples in 0 until (1L shl TOTAL_BITS)) { "sample count out of range: $samples" }
        return RandomAccessFile(file, "rw").use { f ->
            val packed = packed(f) ?: return@use false
            val updated = (packed and ((1L shl TOTAL_BITS) - 1).inv()) or samples
            f.seek(PACKED_FIELD.toLong())
            f.writeLong(updated)
            true
        }
    }

    /** Sample rate · channels · bits · total samples, as the 64-bit field at [PACKED_FIELD]. */
    private fun packed(f: RandomAccessFile): Long? {
        if (f.length() < PACKED_FIELD + 8) return null
        val head = ByteArray(5)
        f.seek(0); f.readFully(head)
        val isFlac = head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()
        // First metadata block must be STREAMINFO (type 0).
        if (!isFlac || (head[4].toInt() and 0x7f) != 0) return null
        f.seek(PACKED_FIELD.toLong())
        return f.readLong()
    }
}
