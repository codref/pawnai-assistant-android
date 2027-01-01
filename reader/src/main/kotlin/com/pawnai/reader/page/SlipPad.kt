package com.pawnai.reader.page

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.pawnai.reader.core.Ink
import com.pawnai.reader.core.Marker
import com.pawnai.reader.core.Stroke

/** The canvas of a post-it: [Ink.SLIP] units wide, as tall as it is given. It holds all of the note's strokes. */
@SuppressLint("ViewConstructor")
class SlipPad(context: Context, epd: EpdDriver) : View(context), Nib.On {
    /** All that stands on it, after each stroke and each go of the eraser. */
    var onInk: (List<Stroke>) -> Unit = {}
    var onTouched: () -> Unit = {}
    override var erasing = false
    override val ready get() = width > 0

    private val nib = Nib(this, epd, this)
    private var strokes: List<Stroke> = emptyList()
    private val sheet = Paint().apply { color = Color.WHITE }
    private val dot = Paint().apply { color = Color.rgb(0x9A, 0x9A, 0x9A) }

    fun show(all: List<Stroke>) {
        if (all == strokes) return
        strokes = all
        nib.rest()
        invalidate()
    }

    fun quiet() { nib.rest(); invalidate() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { nib.unit = w / Ink.SLIP }

    override fun onDraw(c: Canvas) {
        // Not drawColor: a view inside Compose is not clipped, that would white out the page as well.
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sheet)
        // A grid of points, as on a terminal nobody has typed on yet.
        val gap = GRID * nib.unit
        val r = resources.displayMetrics.density * 0.7f
        var y = gap
        while (y < height - gap / 2) { var x = gap; while (x < width - gap / 2) { c.drawRect(x - r, y - r, x + r, y + r, dot); x += gap }; y += gap }
        for (s in strokes) nib.draw(c, s)
        nib.draw(c)
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); nib.rest(); strokes = emptyList() }
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (!has) { nib.rest(); invalidate() } }
    override fun onHoverEvent(e: MotionEvent): Boolean { nib.hover(e); return super.onHoverEvent(e) }

    @SuppressLint("ClickableViewAccessibility") // it is written on; reading and deleting have buttons
    override fun onTouchEvent(e: MotionEvent): Boolean {
        onTouched()
        if (nib.isPen(e)) nib.touch(e)
        return true
    }

    override fun wipe(part: Stroke) {
        val left = strokes.filterNot { it.crossed(part, Marker.ERASER) }
        if (left.size == strokes.size) return
        strokes = left
        invalidate()
    }

    private var before = 0
    override fun begin(wiping: Boolean, x: Float, y: Float) { before = strokes.size }

    override fun done(stroke: Stroke, wiping: Boolean) {
        if (!wiping) strokes = strokes + stroke else if (strokes.size == before) return
        if (!nib.inking && !wiping) invalidate()
        onInk(strokes)
    }

    override fun cancel() = invalidate()

    private companion object { const val GRID = 24f }
}
