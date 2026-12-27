package com.pawnai.assistant.playback

import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.pawnai.assistant.player.Equaliser
import com.pawnai.assistant.player.SpectrumBands
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Equaliser and "level volume" on the player's audio session. Not every phone has them. */
class SoundFx {
    private var effect: DynamicsProcessing? = null
    private var session = 0

    /** Call when the player exists or the settings change. */
    fun apply(sessionId: Int, config: PlaybackConfig) {
        val wanted = config.equaliser || config.levelVolume
        if (!supported || !wanted && effect == null) return
        try {
            if (effect == null || session != sessionId) {
                release()
                session = sessionId
                effect = DynamicsProcessing(0, sessionId, setup())
            }
            val fx = effect ?: return
            val gains = if (config.equaliser) config.gains else Equaliser.fit(emptyList())
            for (i in Equaliser.BANDS.indices) fx.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, Equaliser.cutoffHz(i), gains[i]))
            fx.setMbcBandAllChannelsTo(0, compressor(config.levelVolume))
            fx.setInputGainAllChannelsTo(Equaliser.headroomDb(gains))
            fx.enabled = wanted
        } catch (e: RuntimeException) {
            // Some phones list the effect and then refuse it.
            Log.w(TAG, "sound effects: ${e.message}")
            release()
        }
    }

    fun release() {
        effect?.let { runCatching { it.release() } }
        effect = null
    }

    private fun setup(): DynamicsProcessing.Config = DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, /* channels = */ 2,
        /* preEq = */ true, Equaliser.BANDS.size, /* mbc = */ true, 1, /* postEq = */ false, 0, /* limiter = */ true,
    ).build()

    private fun compressor(on: Boolean) = DynamicsProcessing.MbcBand(
        /* enabled = */ on, /* cutoff = */ 20_000f, /* attack ms = */ 15f, /* release ms = */ 180f, /* ratio = */ 4f,
        /* threshold dB = */ -30f, /* knee dB = */ 10f, /* noise gate dB = */ -80f, /* expander = */ 1f, /* pre gain = */ 0f, /* post gain = */ 9f,
    )

    companion object {
        private const val TAG = "PawnPlayback"
        val supported: Boolean by lazy {
            runCatching { AudioEffect.queryEffects().any { it.type == AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING } }.getOrDefault(false)
        }
    }
}

/**
 * Listens in on what the player sends to the speaker, for the bars on the screen. Costs a copy while
 * someone looks and nothing otherwise; the microphone is not involved.
 */
@OptIn(UnstableApi::class)
class SpectrumTap : TeeAudioProcessor.AudioBufferSink {
    private val ring = FloatArray(RING)
    private var written = 0L
    private var rate = 44_100
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    @Volatile private var askedAt = 0L
    private val window = FloatArray(SpectrumBands.SIZE)
    private var bands = SpectrumBands(0)
    private var count = 0

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = synchronized(ring) {
        rate = sampleRateHz; channels = channelCount.coerceAtLeast(1); this.encoding = encoding
        written = 0
        ring.fill(0f)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (System.nanoTime() - askedAt > UNWATCHED_NS) return
        val b = buffer.asReadOnlyBuffer().order(ByteOrder.nativeOrder())
        synchronized(ring) {
            when (encoding) {
                C.ENCODING_PCM_16BIT -> while (b.remaining() >= 2 * channels) {
                    var sum = 0
                    repeat(channels) { sum += b.short }
                    push(sum / (32768f * channels))
                }
                C.ENCODING_PCM_FLOAT -> while (b.remaining() >= 4 * channels) {
                    var sum = 0f
                    repeat(channels) { sum += b.float }
                    push(sum / channels)
                }
            }
        }
    }

    private fun push(v: Float) { ring[(written % RING).toInt()] = v; written++ }

    /** The bars for what is heard now, one per place in [out]. False while there is no sound to show. */
    fun levels(out: FloatArray): Boolean {
        askedAt = System.nanoTime()
        synchronized(ring) {
            // Written ahead of the speaker by the length of the output buffer.
            val end = written - (rate * AHEAD_S).toLong()
            if (end < SpectrumBands.SIZE || written - end > RING - SpectrumBands.SIZE) return false
            for (i in window.indices) window[i] = ring[((end - window.size + i) % RING).toInt()]
        }
        if (count != out.size) { count = out.size; bands = SpectrumBands(count) }
        bands.levels(window, rate, out)
        return true
    }

    private companion object {
        const val RING = 65_536
        const val AHEAD_S = 0.25
        const val UNWATCHED_NS = 1_000_000_000L
    }
}
