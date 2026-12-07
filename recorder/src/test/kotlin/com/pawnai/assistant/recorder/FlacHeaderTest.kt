package com.pawnai.assistant.recorder

import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FlacHeaderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The header Android's FLAC MediaCodec writes (16 kHz mono 16-bit, total samples 0), then a frame sync. */
    private fun codecOutput(): File = File(tmp.root, "chunk.flac").apply {
        val streamInfo = ByteArray(34).also { d ->
            d[0] = 0x10; d[1] = 0x00; d[2] = 0x10; d[3] = 0x00 // min/max block 4096
            // 16000 Hz (20 bits), 1 channel (3 bits: 0), 16 bits (5 bits: 15), total samples (36 bits): 0
            val packed = (16000L shl 44) or (0L shl 41) or (15L shl 36)
            for (i in 0 until 8) d[10 + i] = (packed ushr (56 - 8 * i)).toByte()
        }
        writeBytes("fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + streamInfo + byteArrayOf(0xff.toByte(), 0xf8.toByte()))
    }

    @Test fun fillsInTheTotalSamplesTheCodecLeftAtZero() {
        val f = codecOutput()
        assertThat(FlacHeader.totalSamples(f)).isEqualTo(0)
        assertThat(FlacHeader.setTotalSamples(f, 960_000)).isTrue()
        assertThat(FlacHeader.totalSamples(f)).isEqualTo(960_000)
        // Sample rate, channels and bits untouched, nothing else moved.
        val packed = f.readBytes().copyOfRange(18, 26).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
        assertThat(packed ushr 44).isEqualTo(16000)
        assertThat((packed ushr 36) and 31).isEqualTo(15)
        assertThat(f.length()).isEqualTo(4 + 4 + 34 + 2L)
    }

    @Test fun leavesOtherFilesAlone() {
        val wav = File(tmp.root, "a.wav").apply { WavEncoder.encode(this, 16000, ShortArray(160)) }
        val before = wav.readBytes()
        assertThat(FlacHeader.setTotalSamples(wav, 160)).isFalse()
        assertThat(wav.readBytes()).isEqualTo(before)
    }
}
