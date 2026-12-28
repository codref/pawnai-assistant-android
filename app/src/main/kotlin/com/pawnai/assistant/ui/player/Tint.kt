package com.pawnai.assistant.ui.player

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min

/** Finds the colour that stands out in a small picture. */
object Tint {
    fun of(bitmap: Bitmap): Color? {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return of(px)
    }

    /** Hues vote with their strength; the winner is lit up enough for a dark page. Null for a grey picture. */
    fun of(pixels: IntArray): Color? {
        val votes = FloatArray(HUES)
        val hues = FloatArray(HUES)
        for (p in pixels) {
            val (h, s, v) = hsv(p)
            val weight = s * s * v
            val i = (h / 360f * HUES).toInt().coerceIn(0, HUES - 1)
            votes[i] += weight
            hues[i] += weight * h
        }
        val best = votes.indices.maxBy { votes[it] }
        if (votes[best] < pixels.size * 0.01f) return null
        return Color.hsv((hues[best] / votes[best]).coerceIn(0f, 359.9f), 0.72f, 1f)
    }

    private fun hsv(argb: Int): Triple<Float, Float, Float> {
        val r = (argb shr 16 and 255) / 255f
        val g = (argb shr 8 and 255) / 255f
        val b = (argb and 255) / 255f
        val hi = max(r, max(g, b))
        val d = hi - min(r, min(g, b))
        val h = when {
            d == 0f -> 0f
            hi == r -> 60f * ((g - b) / d)
            hi == g -> 60f * ((b - r) / d + 2)
            else -> 60f * ((r - g) / d + 4)
        }
        return Triple(if (h < 0) h + 360f else h, if (hi == 0f) 0f else d / hi, hi)
    }

    private const val HUES = 18
}
