package com.pawnai.reader.page

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.pawnai.reader.core.Anchoring
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Article
import com.pawnai.reader.core.Box
import com.pawnai.reader.core.Edit
import com.pawnai.reader.core.Kind
import com.pawnai.reader.core.Marker
import com.pawnai.reader.core.PageLine
import com.pawnai.reader.core.Placed
import com.pawnai.reader.core.Printed
import com.pawnai.reader.core.Scene
import com.pawnai.reader.core.Stroke
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One page of an article, and the pen on it. The pen writes, the eraser (or the pen's side button) wipes, a
 * finger turns pages and opens notes. The page is drawn once into a bitmap; while writing, only the new bit of
 * line is added to it and only that bit of the panel is refreshed.
 */
@SuppressLint("ViewConstructor")
class PageView(context: Context, private val epd: EpdDriver, private val fonts: Fonts) : View(context), Nib.On {
    interface Host {
        fun turn(by: Int)
        fun edit(e: Edit)
        fun open(annotation: String)
        /** The post-it of [note], which may be new. */
        fun slip(note: Annotation)
        fun link(href: String)
        /** A touch in the middle of the page, on nothing in particular. */
        fun middle()
        fun touched()
    }

    var host: Host? = null
    var marker: Marker? = null
    /** Every stroke is handwriting. */
    var writeOnly = false
    /** The pen wipes: for pens without an eraser. */
    override var erasing = false
    /** The next line touched gets a post-it. */
    var picking = false
    /** A post-it lies over the page and is written on: the page is painted when it is done. */
    var held = false
        set(v) { if (field && !v) { field = v; render() } else field = v }
    override val ready get() = bitmap != null
    /** A picture of this article, or null when it is not on the device. */
    var picture: (String) -> Bitmap? = { null }
    /** Clean refresh after this many turns. */
    var cleanEvery = 6

    private var laid: Leaves? = null
    private var page = 0
    private var marks: List<Annotation> = emptyList()
    private var scene: Scene? = null
    private var turns = 0

    private var bitmap: Bitmap? = null
    private val canvas = Canvas()
    private val d = resources.displayMetrics.density

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BLACK; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BLACK }
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fonts.sign; textSize = 11 * d; color = WHITE; letterSpacing = 0.08f }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fonts.mono; textSize = 10.5f * d; color = BLACK; fontVariationSettings = "'wght' 480" }
    private val marker3 = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fonts.sign; color = BLACK }

    /** Notes on this page and where a tap opens them, in px. */
    private class Door(val at: RectF, val id: String, val slip: Boolean = false)
    private val doors = mutableListOf<Door>()
    private val nib = Nib(this, epd, this)
    private val located = HashMap<String, Pair<Any?, IntRange?>>()

    fun show(l: Leaves, index: Int, annotations: List<Annotation>) {
        val turned = l !== laid || index != page
        // The page shows its own edits at once; painting them again would only keep the panel busy.
        if (!turned && kept.associateBy { it.id } == annotations.associateBy { it.id }) return
        if (l !== laid) located.clear()
        laid = l; page = index.coerceIn(0, max(0, l.count - 1)); kept = annotations
        if (turned) sweep = null
        marks = wiped()
        if (turned) nib.rest() // another page: the panel's own ink belongs to the last one
        render()
        if (turned && ++turns >= cleanEvery) { turns = 0; post { epd.clean(this) } }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w <= 0 || h <= 0) return
        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also(canvas::setBitmap)
        render()
    }

    override fun onDraw(c: Canvas) {
        bitmap?.let { c.drawBitmap(it, 0f, 0f, null) }
        nib.draw(c)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        nib.rest()
        removeCallbacks(hold)
        bitmap = null // the page's text does not outlive its screen
    }

    /** A dialog, the cover or another app in front: the pen must not write over it. */
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (!has) { nib.rest(); invalidate() }
    }

    // ── drawing ──────────────────────────────────────────────────────────────

    /** [only]: the one spot that changed, so the panel refreshes no more than that. */
    private fun render(only: Rect? = null) {
        if (bitmap == null) return
        canvas.drawColor(WHITE)
        doors.clear()
        val l = laid
        if (l == null || l.count == 0) { scene = null; invalidate(); return }
        val s = place(l)
        scene = s
        val g = l.geometry(page)
        if (l is PrintedLeaves) l.paint(page, canvas)
        for (p in s.marks) if (!p.annotation.noteOnly) p.words.forEach { highlight(it, over = l is PrintedLeaves) }
        if (l is Laid) { text(l); edge(l) }
        for (p in s.marks) note(p, g, l is PrintedLeaves)
        // While the panel draws the pen's line, a frame of ours would cut into it. The nib shows the page after.
        @Suppress("DEPRECATION") // still what narrows the refresh on e-ink
        if (!nib.inking && !held) { if (only != null) invalidate(only) else invalidate() }
    }

    /** Lines and marks of this page, in dp, for the pen. */
    private fun place(l: Leaves): Scene {
        val g = l.geometry(page)
        val lines = l.lines(page)
        val printed = l.printed(page)
        val box = Box(g.textLeft / d, g.pad / d, (g.textLeft + g.textWidth) / d, (g.height - g.pad) / d)
        val all = marks.mapNotNull { place(it, l, lines, g, printed) }
        // Beside handwriting a chip shrinks to its sign.
        val placed = all.map { p ->
            val chip = p.ink?.takeIf { p.chip } ?: return@map p
            if (all.any { it.margin?.touches(chip) == true }) p.copy(ink = chip.copy(right = chip.left + SIGN)) else p
        }
        return Scene(lines, box, g.marginLeft / d, g.marginWidth / d, placed, printed)
    }

    private fun place(a: Annotation, l: Leaves, lines: List<PageLine>, g: Geometry, printed: Printed?): Placed? {
        val article = l.article
        val range = located.getOrPut(a.id) { a.anchor to locate(article, a) }.let { if (it.first == a.anchor) it.second else locate(article, a).also { r -> located[a.id] = a.anchor to r } }
        val words = ArrayList<Box>()
        var starts = false
        if (range != null) for (ln in lines) {
            val at = article.blocks[ln.block].toDisplay(range.first, range.last + 1)
            val from = max(at.first, ln.start)
            val to = min(at.last + 1, ln.end)
            if (at.isEmpty() || from >= to) continue
            if (words.isEmpty()) starts = article.blocks[ln.block].root[from] <= range.first + 1
            val (x0, x1) = l.span(page, ln, from, to)
            words += Box(x0 / d, ln.box.top, x1 / d, ln.box.bottom)
        }
        val mine = a.printed && printed != null && a.anchor?.pdfPage == printed.page
        if (words.isEmpty() && !mine) return null
        if (mine) {
            // It stands where it was written, even when its words begin on the page before.
            val ink = Scene.origin(printed, 0f, a, 0f).box(a.ink!!.box!!)
            return Placed(a, words.firstOrNull()?.top ?: ink.top, words, ink, starts = true, chip = false)
        }
        // Written on a post-it, or in this PDF's other view: here it is a sign in the margin.
        val chip = a.ink != null && (a.slip || a.printed || printed != null)
        var top = words[0].top
        val ink = if (!starts) null else if (chip) Box(g.marginLeft / d, top + 2, (g.marginLeft + g.marginWidth) / d, top + max(22f, min(30f, words[0].height - 2)))
        else a.ink?.box?.let { b ->
            // A note written lower than the page now ends moves up as a whole.
            top += min(0f, (g.height / d - 4) - (top + b.bottom)).coerceAtLeast(-(top + b.top).coerceAtLeast(0f))
            Box(b.left + g.marginLeft / d, b.top + top, b.right + g.marginLeft / d, b.bottom + top)
        }
        return Placed(a, top, words, ink, starts, chip)
    }

    private fun locate(article: Article, a: Annotation): IntRange? = a.anchor?.let { Anchoring.locate(article.text, it) }?.let { it.start until it.end }

    /** Halftone and a rule under it: a highlight that survives a panel with sixteen greys. */
    private fun highlight(w: Box, over: Boolean) {
        // Printed lines stand close, so there the box is the line itself.
        val r = if (over) RectF(w.left * d, w.top * d, w.right * d, w.bottom * d) else RectF(w.left * d, w.top * d + 2 * d, w.right * d, w.bottom * d - 2 * d)
        canvas.save()
        canvas.clipRect(r)
        // On a printed page the letters are there already: they stay black.
        if (over) line.xfermode = MULTIPLY
        line.color = HATCH; line.strokeWidth = 1.2f * d
        var x = r.left - r.height()
        while (x < r.right) { canvas.drawLine(x, r.bottom, x + r.height(), r.top, line); x += 4.5f * d }
        canvas.restore()
        line.xfermode = null
        line.color = BLACK; line.strokeWidth = (if (over) 1.1f else 1.6f) * d
        canvas.drawLine(r.left, r.bottom, r.right, r.bottom, line)
    }

    private fun text(l: Laid) {
        val g = l.geometry
        val rows = l.pages[page].rows
        var i = 0
        while (i < rows.size) {
            val b = l.article.blocks[rows[i].row.block]
            val lay = l.layouts[rows[i].row.block]
            val left = l.left(rows[i].row.block)
            val top = g.pad + rows[i].top
            var j = i + 1
            when {
                b.kind == Kind.RULE -> circuit(g.textLeft, top + rows[i].row.height / 2, g.textWidth.toFloat())
                b.kind == Kind.IMAGE -> image(b.src, lay, left, top, g.textWidth - l.indents[rows[i].row.block], rows[i].row.height)
                lay != null -> {
                    while (j < rows.size && rows[j].row.block == rows[i].row.block) j++
                    val first = lay.getLineForOffset(rows[i].row.start)
                    val bottom = g.pad + rows[j - 1].top + rows[j - 1].row.height
                    canvas.save()
                    canvas.clipRect(0f, top, g.width.toFloat(), bottom)
                    canvas.translate(left, top - lay.getLineTop(first))
                    lay.draw(canvas)
                    canvas.restore()
                    if (first == 0 && b.marker.isNotEmpty()) bullet(b.marker, left, top + lay.getLineBaseline(0) - lay.getLineTop(0), lay.paint.textSize)
                    if (b.kind == Kind.CODE || b.quote > 0) { line.strokeWidth = (if (b.kind == Kind.CODE) 1f else 2.4f) * d; canvas.drawLine(left - 8 * d, top, left - 8 * d, bottom, line) }
                    if (b.kind == Kind.ROW) { line.strokeWidth = 0.6f * d; canvas.drawLine(g.textLeft, bottom + d, g.textLeft + g.textWidth, bottom + d, line) }
                }
            }
            i = j
        }
    }

    private fun bullet(marker: String, left: Float, baseline: Float, em: Float) {
        if (marker == "•") { val s = em * 0.2f; canvas.drawRect(left - em * 0.75f, baseline - em * 0.42f, left - em * 0.75f + s, baseline - em * 0.42f + s, fill) }
        else { marker3.textSize = em * 0.85f; canvas.drawText(marker, left - marker3.measureText(marker) - em * 0.3f, baseline, marker3) }
    }

    private fun image(src: String, caption: StaticLayout?, left: Float, top: Float, width: Float, height: Float) {
        val room = height - (caption?.height ?: 0) - 4 * d
        val bmp = picture(src)
        var bottom = top + room
        if (bmp != null) {
            val k = min(min(width / bmp.width, room / bmp.height), 1.6f)
            bottom = top + bmp.height * k
            canvas.drawBitmap(bmp, null, RectF(left, top, left + bmp.width * k, bottom), smooth)
        } else {
            // Not here, or gone at its source: say so instead of leaving a hole.
            line.strokeWidth = d
            canvas.drawPath(clipped(RectF(left, top, left + width, bottom), 10 * d), line)
            marker3.textSize = 12 * d
            canvas.drawText("NO PICTURE", left + 14 * d, (top + bottom) / 2 + 4 * d, marker3)
        }
        if (caption != null) { canvas.save(); canvas.translate(left, bottom + 2 * d); caption.draw(canvas); canvas.restore() }
    }

    /** The line between text and margin, drawn as a trace. */
    private fun edge(l: Laid) {
        val g = l.geometry
        val x = if (g.marginRight) g.marginLeft - 7 * d else g.marginLeft + g.marginWidth + 7 * d
        val out = if (g.marginRight) 1 else -1
        line.strokeWidth = 0.8f * d; line.color = GREY
        val p = Path().apply { moveTo(x, g.pad); lineTo(x, g.height * 0.62f); lineTo(x + out * 5 * d, g.height * 0.62f + 5 * d); lineTo(x + out * 5 * d, g.height - g.pad) }
        canvas.drawPath(p, line)
        line.color = BLACK
        canvas.drawRect(x - 2 * d, g.pad - 2 * d, x + 2 * d, g.pad + 2 * d, fill)
    }

    private fun circuit(left: Float, y: Float, width: Float) {
        line.strokeWidth = d
        val m = left + width / 2
        canvas.drawPath(Path().apply { moveTo(left, y); lineTo(m - 14 * d, y); lineTo(m - 8 * d, y - 5 * d); lineTo(m + 8 * d, y - 5 * d); lineTo(m + 14 * d, y); lineTo(left + width, y) }, line)
        canvas.drawRect(m - 2 * d, y - 7 * d, m + 2 * d, y - 3 * d, fill)
    }

    private fun note(p: Placed, g: Geometry, printed: Boolean) {
        val a = p.annotation
        for (w in p.words) if (!a.noteOnly) doors += Door(px(w), a.id)
        if (a.noteOnly && p.words.isNotEmpty() && !(printed && a.printed)) bracket(p, g)
        if (!p.starts) return
        var bottom = (p.words.firstOrNull()?.top ?: p.top) * d
        val at = p.ink?.let(::px)
        if (at != null) {
            if (p.chip) chip(a, at) else {
                val o = scene!!.origin(a, p.top)
                for (s in a.ink!!.strokes) nib.draw(canvas, s.scaled(o.scale), o.x * d, o.y * d)
            }
            bottom = at.bottom
            doors += Door(at, a.id, a.slip)
        }
        if (a.ink == null && a.body.isNotBlank()) {
            // Beside a wide page there is no room for words.
            val w = (g.marginWidth - 8 * d).toInt()
            if (w < 60 * d) { val r = RectF(g.marginLeft, bottom, g.marginLeft + SIGN * d, bottom + 20 * d); chip(a, r); doors += Door(r, a.id); return }
            val t = a.body.replace(Regex("\\s+"), " ")
            val lay = StaticLayout.Builder.obtain(t, 0, t.length, small, w).setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
            canvas.save(); canvas.translate(g.marginLeft + 6 * d, bottom); lay.draw(canvas); canvas.restore()
            line.strokeWidth = 1.4f * d
            canvas.drawLine(g.marginLeft, bottom, g.marginLeft, bottom + lay.height, line)
            doors += Door(RectF(g.marginLeft, bottom, g.marginLeft + g.marginWidth, bottom + lay.height), a.id)
            bottom += lay.height
        }
        val state = when {
            a.answerState == "done" -> "ANSWER"
            a.answerState == "queued" || a.answerState == "working" -> "ASKING"
            a.answerState == "failed" -> "NO ANSWER"
            a.inkState == "unclear" || a.inkState == "failed" -> "WHAT DOES IT SAY?"
            else -> return
        }
        // A chip has a neighbour on the next line: it carries its state itself.
        if (!p.chip) tag(state, if (a.printed && at != null) at.left else g.marginLeft, min(bottom + 4 * d, g.height - 20 * d), a.id)
    }

    private fun px(b: Box) = RectF(b.left * d, b.top * d, b.right * d, b.bottom * d)

    /** Which lines a note belongs to: a node at its first line, and a trace down to its last. */
    private fun bracket(p: Placed, g: Geometry) {
        val out = if (g.marginRight) 1 else -1
        val x = if (g.marginRight) g.marginLeft - 7 * d else g.marginLeft + g.marginWidth + 7 * d
        val top = p.words.first().let { it.top + it.height * 0.5f } * d
        val end = p.words.last().let { it.top + it.height * 0.5f } * d
        if (p.words.size > 1) {
            line.strokeWidth = 2f * d
            val last = p.words.last().bottom * d - 5 * d
            canvas.drawPath(Path().apply { moveTo(x - out * 7 * d, top); lineTo(x - out * 3 * d, top + 4 * d); lineTo(x - out * 3 * d, last - 4 * d); lineTo(x - out * 7 * d, last) }, line)
            for (w in p.words.drop(1).dropLast(1)) { val y = w.midY * d; canvas.drawRect(min(x - out * 3 * d, x - out * 6 * d), y - d, max(x - out * 3 * d, x - out * 6 * d), y + d, fill) }
        }
        if (p.starts) canvas.drawRect(x - 3 * d, top - 3 * d, x + 3 * d, top + 3 * d, fill)
        else if (end > top) { line.strokeWidth = 2f * d; canvas.drawLine(x - out * 3 * d, g.pad, x - out * 3 * d, top + 4 * d, line) }
    }

    /** A post-it, folded to one line: its sign, and what it says once Pawn has read it. */
    private fun chip(a: Annotation, r: RectF) {
        val h = r.height()
        val sign = RectF(r.left, r.top, r.left + SIGN * d, r.bottom)
        canvas.drawPath(clipped(r, 5 * d), Paint(fill).apply { color = WHITE })
        line.strokeWidth = 1.4f * d
        canvas.drawPath(clipped(r, 5 * d), line)
        canvas.drawPath(clipped(sign, 5 * d), fill)
        val mark = when {
            a.answerState == "done" -> "!"
            a.answerState == "queued" || a.answerState == "working" -> "…"
            a.answerState == "failed" || a.inkState == "unclear" || a.inkState == "failed" -> "?"
            else -> ""
        }
        val mid = r.centerY()
        if (mark.isNotEmpty()) canvas.drawText(mark, sign.centerX() - label.measureText(mark) / 2, mid + 4 * d, label)
        else {
            // A sheet with a folded corner.
            val s = 5 * d
            line.color = WHITE; line.strokeWidth = 1.3f * d
            canvas.drawPath(Path().apply { moveTo(sign.centerX() - s, mid - s); lineTo(sign.centerX() + s, mid - s); lineTo(sign.centerX() + s, mid + s * 0.2f); lineTo(sign.centerX() + s * 0.2f, mid + s); lineTo(sign.centerX() - s, mid + s); close() }, line)
            line.color = BLACK
        }
        val room = r.right - sign.right - 14 * d
        if (room < 20 * d) return
        val x = sign.right + 7 * d
        if (a.body.isNotBlank()) {
            val t = TextUtils.ellipsize(a.body.replace(Regex("\\s+"), " "), small, room, TextUtils.TruncateAt.END).toString()
            canvas.drawText(t, x, mid + 3.6f * d, small)
        } else a.ink?.box?.let { b ->
            // Not read yet: the handwriting itself, small.
            val k = min(room / (max(b.width, 1f) * d), (h - 6 * d) / (max(b.height, 1f) * d)).coerceAtMost(0.8f)
            canvas.save()
            canvas.translate(x, mid - b.height * d * k / 2)
            canvas.scale(k, k)
            for (s in a.ink!!.strokes) nib.draw(canvas, s, -b.left * d, -b.top * d)
            canvas.restore()
        }
    }

    private fun tag(text: String, x: Float, y: Float, id: String) {
        val r = RectF(x, y, x + label.measureText(text) + 16 * d, y + 17 * d)
        canvas.drawPath(clipped(r, 5 * d), fill)
        canvas.drawText(text, x + 8 * d, y + 12.5f * d, label)
        doors += Door(RectF(r).apply { inset(-8 * d, -10 * d) }, id)
    }

    private fun clipped(r: RectF, cut: Float) = Path().apply {
        moveTo(r.left + cut, r.top); lineTo(r.right, r.top); lineTo(r.right, r.bottom - cut); lineTo(r.right - cut, r.bottom); lineTo(r.left, r.bottom); lineTo(r.left, r.top + cut); close()
    }

    // ── pen and finger ───────────────────────────────────────────────────────

    /** The eraser's go: what is gone already, though it counts only when the pen lifts. */
    private var sweep: Marker.Sweep? = null
    /** The marks as they are kept, while [marks] shows them half erased. */
    private var kept: List<Annotation> = emptyList()
    /** The pen came down on a folded post-it: it opens instead of being written over. */
    private var knocked: String? = null
    private var downX = 0f
    private var downY = 0f
    private var finger = false
    private val hold = Runnable { if (finger && SystemClock.uptimeMillis() - nib.seen > PALM_MS) { finger = false; pick(downX, downY) } }

    @SuppressLint("ClickableViewAccessibility") // page turns also have buttons and keys
    override fun onTouchEvent(e: MotionEvent): Boolean {
        host?.touched()
        if (nib.isPen(e)) nib.touch(e) else touch(e)
        return true
    }

    override fun onHoverEvent(e: MotionEvent): Boolean { nib.hover(e); return super.onHoverEvent(e) }

    override fun begin(wiping: Boolean, x: Float, y: Float) {
        sweep = scene?.let { if (wiping) marker?.Sweep(it) else null }
        knocked = if (wiping) null else doors.lastOrNull { it.slip && it.at.contains(x * d, y * d) }?.id
    }

    /** What the eraser touched since the last event vanishes now, not when the pen lifts. */
    override fun wipe(part: Stroke) {
        val at = sweep?.over(part) ?: return
        marks = wiped()
        // Room below for the label under a note, and at the side for its bracket.
        render(Rect(((at.left - 16) * d).toInt(), ((at.top - 4) * d).toInt(), ((at.right + 16) * d).toInt(), ((at.bottom + 26) * d).toInt()))
    }

    private fun wiped(): List<Annotation> = sweep?.edits.orEmpty().fold(kept, ::applied)

    override fun cancel() { sweep = null; marks = kept; render() }

    override fun done(stroke: Stroke, wiping: Boolean) {
        val s = scene
        val m = marker
        if (s == null || m == null) return
        if (wiping) {
            // On the page it happened already.
            val done = sweep?.done().orEmpty()
            sweep = null
            commit(done)
            return
        }
        val door = knocked
        if (door != null || picking) {
            nib.rest(); render()
            if (door != null) kept.firstOrNull { it.id == door }?.let { host?.slip(it) } else pick(stroke.box.left * d, stroke.box.midY * d)
            return
        }
        nib.draw(canvas, stroke)
        val e = m.stroke(stroke, s, writeOnly)
        // Not handwriting: the line becomes a highlight, or nothing. The panel must let go of it first.
        if ((e as? Edit.Put)?.annotation?.ink == null) nib.rest()
        commit(listOfNotNull(e))
        render()
    }

    /** Takes the last pen action back. */
    fun undo() {
        val e = marker?.undo().orEmpty()
        if (e.isEmpty()) return
        nib.rest()
        commit(e)
        render()
    }

    private fun commit(all: List<Edit>) {
        kept = all.fold(kept, ::applied)
        marks = wiped()
        all.forEach { host?.edit(it) }
    }

    // ── post-its, and which lines a note belongs to ──────────────────────────

    private fun pick(x: Float, y: Float) {
        val s = scene ?: return
        val on = s.lines.firstOrNull { y / d in it.box.top..it.box.bottom } ?: return
        val door = doors.lastOrNull { it.at.contains(x, y) }?.id
        (kept.firstOrNull { it.id == door } ?: marker?.on(on, s))?.let { nib.rest(); host?.slip(it) }
    }

    /** The lines of this page [a] belongs to, and how many there are to choose from; null when it does not start here. */
    fun lines(a: Annotation): Pair<IntRange, Int>? {
        val s = scene ?: return null
        if (s.marks.any { it.annotation.id == a.id && !it.starts }) return null
        return marker?.span(a, s)?.let { it to s.lines.size }
    }

    /** The first and last line of [a] on this page, in px. */
    fun spot(a: Annotation): RectF? {
        val s = scene ?: return null
        val on = marker?.span(a, s) ?: return null
        return px(s.lines.slice(on).map { it.box }.reduce(Box::join))
    }

    /** Where the trace between text and margin runs, in px. */
    val trace: Float get() = laid?.geometry(page)?.let { g -> if (g.marginRight) g.marginLeft - 7 * d else g.marginLeft + g.marginWidth + 7 * d } ?: 0f

    /** Ties [a] to [count] lines from its first; 0 means the lines its margin ink stands beside. */
    fun cover(a: Annotation, count: Int): Annotation {
        val s = scene ?: return a
        val m = marker ?: return a
        val n = if (count > 0) count else m.beside(a, s.marks.firstOrNull { it.annotation.id == a.id }?.top ?: return a, s)
        if (kept.none { it.id == a.id }) return m.cover(a, n, s)
        val e = m.setCover(a, n, s) as? Edit.Put ?: return a
        commit(listOf(e))
        if (held) { held = false; held = true } else render()
        return e.annotation
    }

    fun note(id: String): Annotation? = kept.firstOrNull { it.id == id }

    /** The panel is not the pen's any more: something else comes up. */
    fun quiet() { nib.rest(); invalidate() }

    /** What stands on the post-it of [a]. */
    fun slip(a: Annotation?): List<Stroke> = marker?.slip(a).orEmpty()

    fun slip(a: Annotation, strokes: List<Stroke>) {
        commit(listOfNotNull(marker?.slip(kept.firstOrNull { it.id == a.id }?.copy(anchor = a.anchor) ?: a, strokes, kept.firstOrNull { it.id == a.id })))
    }

    /** The mark above [a] that it could be part of. */
    fun above(a: Annotation): Annotation? = scene?.let { marker?.above(a, it) }

    fun join(a: Annotation, b: Annotation) { scene?.let { commit(marker?.join(a, b, it).orEmpty()) }; render() }

    private fun applied(to: List<Annotation>, e: Edit): List<Annotation> = when (e) {
        is Edit.Put -> to.filter { it.id != e.annotation.id } + e.annotation
        is Edit.Drop -> to.filter { it.id != e.id }
    }

    private fun touch(e: MotionEvent): Boolean {
        // A hand resting on the panel while the pen writes is not a page turn.
        val resting = SystemClock.uptimeMillis() - nib.seen < PALM_MS || e.pointerCount > 1
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { finger = !resting; downX = e.x; downY = e.y; if (finger) postDelayed(hold, HOLD_MS) }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> finger = false
            MotionEvent.ACTION_MOVE -> { if (resting) finger = false; if (hypot(e.x - downX, e.y - downY) > 14 * d) removeCallbacks(hold) }
            MotionEvent.ACTION_UP -> if (finger && !resting) {
                val dx = e.x - downX
                val dy = e.y - downY
                if (abs(dx) > 50 * d && abs(dx) > 1.5f * abs(dy)) host?.turn(if (dx < 0) 1 else -1)
                else if (hypot(dx, dy) < 14 * d) tap(e.x, e.y)
            }
        }
        if (e.actionMasked != MotionEvent.ACTION_DOWN && e.actionMasked != MotionEvent.ACTION_MOVE) { removeCallbacks(hold); finger = false }
        return true
    }

    private fun tap(x: Float, y: Float) {
        if (picking) return pick(x, y)
        doors.lastOrNull { it.at.contains(x, y) }?.let { door ->
            if (door.slip) kept.firstOrNull { it.id == door.id }?.let { host?.slip(it) } else host?.open(door.id)
            return
        }
        laid?.link(page, x, y)?.let { host?.link(it); return }
        when {
            x < width * 0.3f -> host?.turn(-1)
            x > width * 0.55f -> host?.turn(1)
            else -> host?.middle()
        }
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GREY = 0xFF888888.toInt()
        const val HATCH = 0xFFB4B4B4.toInt()
        const val PALM_MS = 700L
        const val HOLD_MS = 500L
        /** A folded post-it's sign, in dp. */
        const val SIGN = 24f
        val MULTIPLY = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    }
}
