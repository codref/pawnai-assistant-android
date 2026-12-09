package com.pawnai.assistant.ui.insights

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import com.pawnai.assistant.sensors.HeatCell
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.ln
import kotlin.math.max

/**
 * Time-spent heatmap: each [HeatCell] is a radial blob whose strength grows with the log of the dwell.
 * Blobs are summed as alpha on a quarter-resolution bitmap, then the alpha is mapped through a
 * cyan → green → amber → red ramp and the bitmap is scaled up (filtered) over the map.
 */
class HeatmapOverlay : Overlay() {
    var cells: List<HeatCell> = emptyList()
    var cellM: Double = 150.0

    private var bmp: Bitmap? = null
    private var px = IntArray(0)
    private val blob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blit = Paint(Paint.FILTER_BITMAP_FLAG)
    private val point = Point()
    private val geo = GeoPoint(0.0, 0.0)
    private val dst = Rect()

    private val lut = IntArray(256) { a ->
        val t = a / 255f
        val stops = floatArrayOf(0f, 0.35f, 0.65f, 1f)
        val colors = intArrayOf(0x3DE7FF, 0x7DFFB0, 0xFFB020, 0xFF3D6E)
        var k = 0
        while (k < stops.size - 2 && t > stops[k + 1]) k++
        val f = ((t - stops[k]) / (stops[k + 1] - stops[k])).coerceIn(0f, 1f)
        fun ch(c0: Int, c1: Int, shift: Int) = (((c0 shr shift) and 0xff) * (1 - f) + ((c1 shr shift) and 0xff) * f).toInt()
        val alpha = if (a < 4) 0 else (60 + t * 170).toInt().coerceAtMost(230)
        Color.argb(alpha, ch(colors[k], colors[k + 1], 16), ch(colors[k], colors[k + 1], 8), ch(colors[k], colors[k + 1], 0))
    }

    override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
        if (shadow || cells.isEmpty() || map.width == 0 || map.height == 0) return
        val w = (map.width / SCALE).coerceAtLeast(1)
        val h = (map.height / SCALE).coerceAtLeast(1)
        val b = bmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            bmp?.recycle(); bmp = it; px = IntArray(w * h)
        }
        b.eraseColor(Color.TRANSPARENT)
        val cv = Canvas(b)
        val proj = map.projection
        val r = max(proj.metersToPixels(cellM.toFloat()) * 1.25f, 14f) / SCALE
        val top = ln(1.0 + (cells.maxOf { it.weightMs } / 60_000.0))
        for (cell in cells) {
            geo.setCoords(cell.lat, cell.lon)
            proj.toPixels(geo, point)
            val x = point.x / SCALE.toFloat()
            val y = point.y / SCALE.toFloat()
            if (x < -r || y < -r || x > w + r || y > h + r) continue
            val strength = (0.18 + 0.82 * ln(1.0 + cell.weightMs / 60_000.0) / top.coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
            blob.shader = RadialGradient(x, y, r, Color.argb((strength * 200).toInt(), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawCircle(x, y, r, blob)
        }
        b.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) px[i] = lut[px[i] ushr 24]
        b.setPixels(px, 0, w, 0, 0, w, h)
        dst.set(0, 0, map.width, map.height)
        c.drawBitmap(b, null, dst, blit)
    }

    override fun onDetach(mapView: MapView?) {
        bmp?.recycle(); bmp = null
        super.onDetach(mapView)
    }

    private companion object { const val SCALE = 4 }
}

/** A labelled point on the map: a top place (rank or ⌂) or a mark (🅿 / ◎). */
data class Pin(val lat: Double, val lon: Double, val text: String, val color: Int, val ring: Boolean)

/** HUD-style pins: a dark disc with a neon ring and a short label beside it. */
class PinsOverlay(private val density: Float) : Overlay() {
    var pins: List<Pin> = emptyList()
    private val point = Point()
    private val geo = GeoPoint(0.0, 0.0)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDD05080C.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * density }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * density; typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER
    }

    override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val r = 11 * density
        for (p in pins) {
            geo.setCoords(p.lat, p.lon)
            map.projection.toPixels(geo, point)
            val x = point.x.toFloat()
            val y = point.y.toFloat()
            if (x < -r || y < -r || x > map.width + r || y > map.height + r) continue
            ring.color = p.color
            text.color = p.color
            if (p.ring) {
                c.drawCircle(x, y, r, fill)
                c.drawCircle(x, y, r, ring)
                c.drawText(p.text, x, y + text.textSize / 3, text)
            } else {
                c.drawCircle(x, y, 4 * density, ring)
                c.drawText(p.text, x, y - 8 * density, text)
            }
        }
    }
}
