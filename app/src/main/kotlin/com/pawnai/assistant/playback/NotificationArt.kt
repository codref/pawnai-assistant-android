package com.pawnai.assistant.playback

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache
import java.io.ByteArrayOutputStream

/**
 * Cover art for the media session when an item has none of its own (articles, narrations, stations
 * without a logo). Without artwork the system media player (the quick-settings card, the lock
 * screen) falls back to a pale tint with low-contrast text; a dark HUD tile in the app's colours
 * makes it tint dark and keeps the title and controls readable.
 */
internal object NotificationArt {
    private const val SIZE = 512
    private const val VOID = 0xFF05080C.toInt()
    const val CYAN = 0xFF3DE7FF.toInt()
    const val AMBER = 0xFFFFB020.toInt()

    private val cache = LruCache<String, ByteArray>(16)

    /** PNG bytes of a tile with [title]'s initials and a [label] (e.g. "RADIO"), tinted [accent]. */
    fun png(title: String, label: String, accent: Int): ByteArray {
        val key = "$accent|$label|$title"
        cache.get(key)?.let { return it }
        val bytes = ByteArrayOutputStream().also { render(title, label, accent).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        cache.put(key, bytes)
        return bytes
    }

    private fun render(title: String, label: String, accent: Int): Bitmap {
        val bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = SIZE.toFloat()
        c.drawColor(VOID)
        // A soft glow of the accent from the top-left corner, fading into the dark.
        c.drawRect(0f, 0f, s, s, Paint().apply {
            shader = RadialGradient(s * 0.25f, s * 0.2f, s * 0.95f, withAlpha(accent, 0x55), withAlpha(accent, 0), Shader.TileMode.CLAMP)
        })
        // Scan lines, as on the HUD.
        val line = Paint().apply { color = withAlpha(accent, 0x10); strokeWidth = 2f }
        var y = 0f
        while (y < s) { c.drawLine(0f, y, s, y, line); y += 8f }
        // Frame with cut corner ticks.
        val inset = s * 0.08f
        val frame = RectF(inset, inset, s - inset, s - inset)
        c.drawRoundRect(frame, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f; color = withAlpha(accent, 0x99)
        })
        val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f; color = accent; strokeCap = Paint.Cap.ROUND }
        val t = s * 0.09f
        c.drawLine(frame.left, frame.top + t, frame.left, frame.top, tick); c.drawLine(frame.left, frame.top, frame.left + t, frame.top, tick)
        c.drawLine(frame.right - t, frame.bottom, frame.right, frame.bottom, tick); c.drawLine(frame.right, frame.bottom, frame.right, frame.bottom - t, tick)
        // Initials, large and centred.
        val initials = title.split(' ', '-', '_').filter { it.isNotBlank() && it.first().isLetterOrDigit() }
            .take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "♪" }
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = if (initials.length > 1) s * 0.30f else s * 0.36f
            textAlign = Paint.Align.CENTER
            shader = LinearGradient(0f, s * 0.3f, 0f, s * 0.62f, accent, withAlpha(accent, 0xAA), Shader.TileMode.CLAMP)
            setShadowLayer(24f, 0f, 0f, withAlpha(accent, 0x99))
        }
        c.drawText(initials, s / 2, s * 0.52f - (big.ascent() + big.descent()) / 2 - s * 0.04f, big)
        // Label under a thin rule.
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = s * 0.065f; textAlign = Paint.Align.CENTER; color = withAlpha(accent, 0xCC); letterSpacing = 0.3f
        }
        c.drawLine(s * 0.36f, s * 0.70f, s * 0.64f, s * 0.70f, Paint().apply { color = withAlpha(accent, 0x66); strokeWidth = 3f })
        c.drawText(label.uppercase(), s / 2, s * 0.79f, small)
        return bmp
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)
}
