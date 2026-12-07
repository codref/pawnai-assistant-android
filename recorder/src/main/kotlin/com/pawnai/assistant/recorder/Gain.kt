package com.pawnai.assistant.recorder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Input gain for a take or for ambient listening. [auto]: the gain follows the voice (an AGC) between
 * 0 dB and [db]; otherwise a fixed [db]. The phone's own microphone, with the platform's processing off,
 * records far too quietly for anyone not right next to it: this is what lifts it.
 */
data class GainSetting(val auto: Boolean = true, val db: Float = 18f) {
    fun clamped() = copy(db = db.coerceIn(0f, MAX_DB))

    /** "auto ≤18 dB" or "+12 dB". */
    fun label(): String = if (auto) "auto ≤${db.toInt()} dB" else "+${db.toInt()} dB"

    companion object {
        const val MAX_DB = 30f
    }
}

/** Scaling with a soft knee above ~-3 dBFS, so loud syllables bend instead of hard-clipping. */
object SoftGain {
    fun apply(buf: ShortArray, db: Float): ShortArray {
        if (db <= 0.01f) return buf
        val g = 10.0.pow(db / 20.0)
        val knee = 0.7 * 32767
        val room = 32767 - knee
        for (i in buf.indices) {
            val x = buf[i] * g
            val a = abs(x)
            val y = if (a <= knee) a else knee + room * tanh((a - knee) / room)
            buf[i] = (if (x < 0) -y else y).toInt().toShort()
        }
        return buf
    }

    /** Linear peak of [frame], 0..1. */
    fun peak(frame: ShortArray): Float {
        var p = 0
        for (s in frame) {
            val a = if (s < 0) -s.toInt() else s.toInt()
            if (a > p) p = a
        }
        return p / 32768f
    }
}

/**
 * Applies a [GainSetting] to microphone frames, in place, from one coroutine. The setting can change
 * live (the Console's gain knob). In auto mode, per 40 ms frame:
 *
 * - frames under the noise floor leave the gain where it is (room noise is not lifted between sentences);
 * - when the boosted peak would pass [TARGET_DBFS] the gain drops fast, at once if it would reach the
 *   soft knee ([KNEE_DBFS]);
 * - otherwise, after a short hold, it climbs slowly ([RELEASE_DB_PER_FRAME]) toward the level that brings
 *   the voice's peaks to the target, never above the setting's ceiling.
 */
class InputGain(setting: GainSetting = GainSetting()) {
    private val _setting = MutableStateFlow(setting.clamped())
    val setting: StateFlow<GainSetting> = _setting.asStateFlow()

    /** The gain being applied now, rounded to 0.5 dB (so it changes a few times a second at most). */
    private val _appliedDb = MutableStateFlow(initial(setting.clamped()))
    val appliedDb: StateFlow<Float> = _appliedDb.asStateFlow()

    @Volatile private var current = initial(setting.clamped())
    private var hold = 0

    fun set(s: GainSetting) {
        val c = s.clamped()
        val was = _setting.value
        _setting.value = c
        // Manual: the knob is the gain. Auto: start from where it was, under the new ceiling.
        current = if (!c.auto) c.db else if (!was.auto) minOf(c.db, current) else minOf(current, c.db)
        publish()
    }

    fun update(f: (GainSetting) -> GainSetting) = set(f(_setting.value))

    /** Back to [s], gain at its starting point (a new take, ambient switched on). */
    fun reset(s: GainSetting) {
        _setting.value = s.clamped()
        current = initial(_setting.value)
        hold = 0
        publish()
    }

    fun process(frame: ShortArray): ShortArray {
        val s = _setting.value
        if (s.auto) adapt(SoftGain.peak(frame), s.db) else current = s.db
        publish()
        return SoftGain.apply(frame, current)
    }

    private fun adapt(peak: Float, ceiling: Float) {
        if (peak < NOISE_FLOOR) return
        val peakDb = 20f * log10(peak.coerceAtLeast(1e-6f))
        val wanted = (TARGET_DBFS - peakDb).coerceIn(0f, ceiling)
        if (wanted < current) {
            // Into the knee: straight down; just over the target: a few dB per frame.
            current = if (peakDb + current > KNEE_DBFS) wanted else maxOf(wanted, current - ATTACK_DB_PER_FRAME)
            hold = HOLD_FRAMES
        } else if (hold > 0) {
            hold--
        } else {
            current = minOf(wanted, current + RELEASE_DB_PER_FRAME)
        }
        current = current.coerceIn(0f, ceiling)
    }

    private fun publish() {
        val r = (current * 2).roundToInt() / 2f
        if (r != _appliedDb.value) _appliedDb.value = r
    }

    companion object {
        /** Where the voice's peaks are brought to (the soft knee starts at -3 dBFS). */
        const val TARGET_DBFS = -9f
        /** -50 dBFS: below this a frame is silence, the gain does not chase it. */
        const val KNEE_DBFS = -3f
        const val NOISE_FLOOR = 0.00316f
        const val ATTACK_DB_PER_FRAME = 3f
        /** 0.1 dB per 40 ms frame = 2.5 dB/s. */
        const val RELEASE_DB_PER_FRAME = 0.1f
        /** 1 s without raising the gain after it dropped. */
        const val HOLD_FRAMES = 25

        /** Auto starts halfway to the ceiling, so the first words are not lost while it climbs. */
        private fun initial(s: GainSetting) = if (s.auto) s.db / 2 else s.db
    }
}
