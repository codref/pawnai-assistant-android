package com.pawnai.assistant.ui.hud

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * Artwork for what has none: a neon scene (sun, skyline, grid) worked out from the album and artist, so the
 * same record always looks the same, here and in the portal (portal/src/lib/coverArt.ts is the original).
 */
data class CoverArt(val a: Color, val b: Color, val sunY: Int, val sunR: Int, val bars: List<Int>, val glyph: String) {

    /** Draws the scene in a [size]×[size] square. */
    fun draw(canvas: Canvas, size: Float) {
        val u = size / 100f
        val sky = SKY.toArgb()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = a.toArgb() }
        canvas.save()
        canvas.clipRect(0f, 0f, size, size)
        fill.color = sky
        canvas.drawRect(0f, 0f, size, size, fill)
        fill.color = b.copy(alpha = 0.9f).toArgb()
        canvas.drawCircle(50 * u, sunY * u, sunR * u, fill)
        fill.color = sky
        for (y in intArrayOf(0, 5, 10)) canvas.drawRect(20 * u, (sunY + y) * u, 80 * u, (sunY + y + 1 + y / 5) * u, fill)
        fill.color = a.copy(alpha = 0.35f).toArgb()
        bars.forEachIndexed { i, h -> canvas.drawRect((i * 11.2f + 1) * u, (66 - h) * u, (i * 11.2f + 10) * u, 66 * u, fill) }
        line.strokeWidth = u
        canvas.drawLine(0f, 66 * u, size, 66 * u, line)
        line.strokeWidth = 0.5f * u
        line.alpha = 178
        val rays = Path()
        for (x in RAYS) { rays.moveTo(50 * u, 66 * u); rays.lineTo(x * u, size) }
        canvas.drawPath(rays, line)
        line.alpha = 153
        for (y in intArrayOf(72, 81, 94)) canvas.drawLine(0f, y * u, size, y * u, line)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = a.toArgb(); textSize = 18 * u; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        canvas.drawText(glyph, 7 * u, 20 * u, text)
        canvas.restore()
    }

    companion object {
        private val SKY = Color(0xFF0A0F1A)
        private val RAYS = intArrayOf(-60, -20, 10, 35, 50, 65, 90, 120, 160)
        /** The portal's switch inks: neon, ice, toxic, volt, ember, red, hot, violet. */
        val INKS = listOf(0xFF5CE1FF, 0xFF3DFFF0, 0xFF3DFFB0, 0xFFFFD23F, 0xFFFF9E3D, 0xFFFF3B5C, 0xFFFF4D9A, 0xFFB98CFF).map { Color(it) }

        /** FNV-1a over the UTF-16 units, as an unsigned 32-bit number. */
        fun hash(text: String): Long {
            var h = -2128831035 // 2166136261 as a signed Int
            for (c in text) h = (h xor c.code) * 16777619
            return h.toLong() and 0xFFFFFFFFL
        }

        fun of(seed: String): CoverArt {
            val text = seed.ifBlank { "♪" }
            var h = hash(text.lowercase())
            fun take(n: Int): Int {
                val v = (h % n).toInt()
                h = ((h.toInt() xor (h ushr 7).toInt()) * -1640531535).toLong() and 0xFFFFFFFFL // 2654435761
                return v
            }
            val a = take(INKS.size)
            val b = (a + 2 + take(INKS.size - 3)) % INKS.size
            return CoverArt(
                a = INKS[a], b = INKS[b], sunY = 34 + take(16), sunR = 14 + take(12), bars = List(9) { 4 + take(22) },
                glyph = text.substringBefore('|').let { t -> t.firstOrNull(Char::isLetter) ?: t.firstOrNull(Char::isDigit) ?: '♪' }.uppercase(),
            )
        }
    }
}
