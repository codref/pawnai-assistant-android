package com.pawnai.assistant.recording

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import com.pawnai.assistant.recorder.ChunkEncoder
import com.pawnai.assistant.recorder.FlacHeader
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * FLAC through the platform encoder (`audio/flac`, in every Android since 8.0): no native build. The
 * codec's first output (codec config) is the `fLaC` marker and STREAMINFO; the frames follow, so the
 * output written in order is a complete FLAC file, once STREAMINFO's total-sample count (left at 0 by the
 * codec) is filled in ([FlacHeader]). Where the encoder is missing ([available] false) the
 * recorder records WAV instead.
 */
object FlacCodecEncoder : ChunkEncoder {
    private const val TIMEOUT_US = 10_000L
    private const val COMPRESSION = 5

    val available: Boolean by lazy {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, 16000, 1)
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(f) != null
    }

    override fun encode(file: File, sampleRate: Int, pcm: ShortArray) {
        check(available) { "no FLAC encoder on this device" }
        file.parentFile?.mkdirs()
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, COMPRESSION)
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC)
        val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { pcm.forEach { putShort(it) } }.array()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            FileOutputStream(file).use { out ->
                var offset = 0
                var inputDone = false
                var samplesIn = 0L
                val info = MediaCodec.BufferInfo()
                while (true) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            buf.clear()
                            val n = minOf(buf.remaining() and 1.inv(), bytes.size - offset)
                            buf.put(bytes, offset, n)
                            val ptsUs = samplesIn * 1_000_000 / sampleRate
                            offset += n
                            samplesIn += n / 2
                            inputDone = offset >= bytes.size
                            codec.queueInputBuffer(i, 0, n, ptsUs, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (o >= 0) {
                        if (info.size > 0) {
                            val buf = codec.getOutputBuffer(o)!!
                            val chunk = ByteArray(info.size)
                            buf.position(info.offset); buf.get(chunk)
                            out.write(chunk)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        // The codec leaves STREAMINFO's total samples at 0: soundfile on the server then cannot read the file.
        check(FlacHeader.setTotalSamples(file, pcm.size.toLong())) { "encoder output is not a FLAC stream" }
    }
}
