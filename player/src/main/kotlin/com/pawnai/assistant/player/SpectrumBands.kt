package com.pawnai.assistant.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Sound → bars: the last [SIZE] samples as [bands] levels from 0 to 1, low notes first. */
class SpectrumBands(private val bands: Int) {
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1))).toFloat() }

    fun levels(samples: FloatArray, sampleRate: Int, out: FloatArray) {
        for (i in 0 until SIZE) { re[i] = samples[i] * window[i]; im[i] = 0f }
        fft(re, im)
        val binHz = sampleRate.toDouble() / SIZE
        var low = LOW_HZ
        val ratio = (minOf(HIGH_HZ, sampleRate / 2.0) / LOW_HZ).pow(1.0 / bands)
        for (b in 0 until minOf(bands, out.size)) {
            val high = low * ratio
            val from = (low / binHz).toInt().coerceIn(1, SIZE / 2 - 1)
            val to = (high / binHz).toInt().coerceIn(from, SIZE / 2 - 1)
            var peak = 0f
            for (i in from..to) peak = maxOf(peak, sqrt(re[i] * re[i] + im[i] * im[i]))
            // A full-scale tone through the window peaks at SIZE / 4. High notes carry less energy: lift them.
            val db = 20 * log10(peak / (SIZE / 4f) + 1e-6) + b * TILT_DB / bands
            out[b] = ((db + FLOOR_DB) / FLOOR_DB).coerceIn(0.0, 1.0).toFloat()
            low = high
        }
    }

    companion object {
        const val SIZE = 1024
        private const val LOW_HZ = 45.0
        private const val HIGH_HZ = 14_000.0
        private const val FLOOR_DB = 58.0
        private const val TILT_DB = 18.0

        /** In-place radix-2 transform. */
        fun fft(re: FloatArray, im: FloatArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    val r = re[i]; re[i] = re[j]; re[j] = r
                    val m = im[i]; im[i] = im[j]; im[j] = m
                }
            }
            var len = 2
            while (len <= n) {
                val angle = -2 * PI / len
                val wr = cos(angle).toFloat()
                val wi = sin(angle).toFloat()
                for (i in 0 until n step len) {
                    var cr = 1f
                    var ci = 0f
                    for (k in i until i + len / 2) {
                        val h = k + len / 2
                        val tr = re[h] * cr - im[h] * ci
                        val ti = re[h] * ci + im[h] * cr
                        re[h] = re[k] - tr; im[h] = im[k] - ti
                        re[k] += tr; im[k] += ti
                        val nr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = nr
                    }
                }
                len = len shl 1
            }
        }
    }
}
