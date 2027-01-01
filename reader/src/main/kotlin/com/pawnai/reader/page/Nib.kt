package com.pawnai.reader.page

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.pawnai.reader.core.Stroke
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The pen on a view: collects its points and sees to it that somebody draws them. Where the panel can, it draws the
 * line itself and the view stays silent until the pen rests; elsewhere the view shows the line with [draw].
 * [unit] is how many pixels one unit of a stroke takes.
 */
class Nib(private val view: View, private val epd: EpdDriver, private val on: On, var unit: Float = view.resources.displayMetrics.density) {
    interface On {
        /** The pen wipes, whatever it is: for pens without an eraser. */
        val erasing: Boolean
        /** Nothing to write on yet. */
        val ready: Boolean
        fun begin(wiping: Boolean, x: Float, y: Float) {}
        /** The eraser went on: [part] starts where the last part ended. */
        fun wipe(part: Stroke)
        fun done(stroke: Stroke, wiping: Boolean)
        fun cancel()
    }

    /** The panel draws; a frame of ours would cut into its line. */
    var inking = false
        private set
    /** When the pen was last near: a hand on the glass right after is no finger. */
    var seen = 0L
        private set

    private var points = FloatArray(0)
    private var count = 0
    private var swept = 0
    private var wiping = false
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val calm = Runnable { rest(); view.invalidate() }

    fun isPen(e: MotionEvent) = e.getToolType(0).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    /** The page takes over from the panel, now. */
    fun rest() {
        view.removeCallbacks(calm)
        epd.ink(view, false, 0f)
        inking = false
        epd.writing(false)
    }

    /** The pen announces itself before it touches: by then the panel is ready for it. */
    fun hover(e: MotionEvent) {
        if (!isPen(e)) return
        seen = SystemClock.uptimeMillis()
        if (e.actionMasked != MotionEvent.ACTION_HOVER_EXIT && on.ready) { aim(e); view.postDelayed(calm, CALM_MS) }
    }

    private fun aim(e: MotionEvent) {
        wiping = on.erasing || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER || e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY) != 0
        if (wiping && inking) { rest(); view.invalidate() } // the panel's own ink cannot be wiped: the page takes over
        view.removeCallbacks(calm)
        if (epd.inks && !wiping) { epd.ink(view, true, width(0.5f)); inking = true } else epd.writing(true)
    }

    fun touch(e: MotionEvent) {
        seen = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // No requestUnbufferedDispatch here: on the Note3 (Android 10) nothing arrives after it.
                count = 0; swept = 0
                aim(e)
                on.begin(wiping, e.x / unit, e.y / unit)
                add(e.x, e.y, e.pressure)
            }
            MotionEvent.ACTION_MOVE -> {
                for (h in 0 until e.historySize) add(e.getHistoricalX(h), e.getHistoricalY(h), e.getHistoricalPressure(h))
                add(e.x, e.y, e.pressure)
            }
            MotionEvent.ACTION_UP -> {
                add(e.x, e.y, e.pressure)
                sweep()
                view.postDelayed(calm, CALM_MS)
                if (count == 0) return
                val s = Stroke(points.copyOf(count))
                count = 0
                on.done(s, wiping)
            }
            MotionEvent.ACTION_CANCEL -> { count = 0; rest(); on.cancel() }
        }
        sweep()
    }

    private fun sweep() {
        if (!wiping || swept >= count) return
        val part = Stroke(points.copyOfRange(max(0, swept - 3), count))
        swept = count
        on.wipe(part)
    }

    private fun add(x: Float, y: Float, p: Float) {
        val near = 0.6f * view.resources.displayMetrics.density
        if (count > 0 && hypot(x - points[count - 3] * unit, y - points[count - 2] * unit) < near) return
        if (count + 3 > points.size) points = points.copyOf(max(768, points.size * 2))
        points[count] = x / unit; points[count + 1] = y / unit; points[count + 2] = p
        val i = max(0, count - 3)
        count += 3
        if (inking || wiping) return
        val x0 = points[i] * unit
        val y0 = points[i + 1] * unit
        val pad = (width(p) + 3).toInt()
        @Suppress("DEPRECATION") // still what narrows the refresh on e-ink
        view.invalidate(Rect(min(x0, x).toInt() - pad, min(y0, y).toInt() - pad, max(x0, x).toInt() + pad, max(y0, y).toInt() + pad))
    }

    /** The line being written, over the page: touching the page's bitmap would upload all of it for every bit of ink. */
    fun draw(c: Canvas) { if (count > 0 && !inking && !wiping) draw(c, Stroke(points.copyOf(count))) }

    fun draw(c: Canvas, s: Stroke, dx: Float = 0f, dy: Float = 0f) {
        for (i in 0 until s.size) {
            val j = max(0, i - 1)
            line.strokeWidth = width((s.p(i) + s.p(j)) / 2)
            c.drawLine(s.x(j) * unit + dx, s.y(j) * unit + dy, s.x(i) * unit + dx, s.y(i) * unit + dy, line)
        }
    }

    private fun width(pressure: Float) = (0.9f + 1.5f * pressure.coerceIn(0f, 1f)) * unit

    companion object { const val CALM_MS = 900L }
}
