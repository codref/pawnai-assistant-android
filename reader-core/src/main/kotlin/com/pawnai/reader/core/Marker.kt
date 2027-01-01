package com.pawnai.reader.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A mark as it stands on the visible page, in dp. */
data class Placed(
    val annotation: Annotation,
    /** Top of the passage's first line: what its ink is measured from. */
    val top: Float,
    /** The highlighted words, one box per line on this page. */
    val words: List<Box>,
    /** Where its ink is drawn; for what is written elsewhere, its chip. */
    val ink: Box?,
    /** False on a page where a highlight only goes on: its notes live where it starts. */
    val starts: Boolean = true,
    /** Shown as a sign only: a post-it, or ink of a PDF's other view. */
    val chip: Boolean = annotation.slip,
) {
    /** Handwriting on the page itself. */
    val margin: Box? get() = ink.takeIf { !chip }
}

/** A printed page on the screen: its number, where its corner is, and how many dp a point of it takes. */
class Printed(val page: Int, val x: Float, val y: Float, val scale: Float)

/** What the ink of a mark is measured from, in dp, and how large its unit is. */
class Origin(val x: Float, val y: Float, val scale: Float = 1f) {
    fun local(s: Stroke) = s.moved(-x, -y).scaled(1 / scale)
    fun box(b: Box) = Box(x + b.left * scale, y + b.top * scale, x + b.right * scale, y + b.bottom * scale)
}

/** The visible page. */
class Scene(
    val lines: List<PageLine>,
    val text: Box,
    val marginLeft: Float,
    val marginWidth: Float,
    val marks: List<Placed>,
    val printed: Printed? = null,
) {
    val marginRight: Boolean get() = marginLeft >= text.right

    /** [top] is where the first line of its passage begins. */
    fun origin(a: Annotation, top: Float): Origin = origin(printed, marginLeft, a, top)

    companion object {
        fun origin(printed: Printed?, marginLeft: Float, a: Annotation, top: Float): Origin {
            val at = a.anchor
            return if (printed == null || at?.pdfPage != printed.page) Origin(marginLeft, top)
            else Origin(printed.x + at.pdfX * printed.scale, printed.y + at.pdfY * printed.scale, printed.scale)
        }
    }
}

sealed interface Edit {
    data class Put(val annotation: Annotation) : Edit
    data class Drop(val id: String) : Edit
}

/** Turns pen and eraser into edits of an article's marks, and can take the last ones back. */
class Marker(private val article: Article, private val itemId: String, private val now: () -> Long, private val newId: () -> String) {
    /** Adds to a new anchor where the text is from: the part of a book, its page. */
    var place: (TextAnchor) -> TextAnchor = { it }
    private var lastHighlight = ""
    private var highlightAt = 0L
    private var lastNote = ""
    private var noteAt = 0L
    /** What each action changed, as it was before. One action may touch several notes. */
    private val undo = ArrayDeque<List<Pair<String, Annotation?>>>()
    /** A margin note belongs to all the lines it is written beside, not only to the first. */
    var wide = true

    /** [old] knows where its ink stands on a printed page: other words do not move it. */
    private fun at(start: Int, end: Int, old: TextAnchor? = null): TextAnchor? = TextAnchor.at(article.text, start, end)?.let(place)
        ?.let { if (old?.pdfPage == null) it else it.copy(pdfPage = old.pdfPage, pdfX = old.pdfX, pdfY = old.pdfY) }

    val canUndo: Boolean get() = undo.isNotEmpty()

    /** [writeOnly]: the user asked for handwriting only, so an underline is just a line. */
    fun stroke(s: Stroke, scene: Scene, writeOnly: Boolean = false): Edit? {
        val t = now()
        val going = scene.marks.firstOrNull { it.annotation.id == lastNote && it.ink != null }
            ?.takeIf { t - noteAt < PAUSE_MS && it.margin?.grown(NEAR_ACTIVE)?.touches(s.box) == true }
        return when (val m = Recognizer(scene.lines, scene.text, scene.marginRight, scene.printed != null).read(s, writeOnly || going != null)) {
            is Mark.Highlight -> highlight(m, scene, t)
            is Mark.Writing -> write(s, m.line, scene, going, t)
        }
    }

    private fun highlight(m: Mark.Highlight, scene: Scene, t: Long): Edit? {
        val a = article.blocks[m.first.block].toRoot(m.from, max(m.from + 1, m.to))?.first ?: return null
        val lastBlock = article.blocks[m.last.block]
        val b = lastBlock.toRoot(m.last.start, max(m.last.start + 1, min(m.to, lastBlock.text.length)))?.last ?: return null
        var (start, end) = Passage.words(article.text, a, b + 1)
        if (end <= start) return null
        // A second underline that touches or continues the first one makes it longer.
        val same = scene.marks.map { it.annotation }.firstOrNull { x ->
            val at = range(x) ?: return@firstOrNull false
            if (x.noteOnly) return@firstOrNull false
            val overlap = at.first < end && start < at.second
            val next = x.id == lastHighlight && t - highlightAt < CONTINUE_MS && (blankBetween(at.second, start) || blankBetween(end, at.first))
            overlap || next
        }
        if (same != null) range(same)!!.let { start = min(start, it.first); end = max(end, it.second) }
        val anchor = at(start, end, same?.anchor) ?: return null
        val out = (same ?: Annotation(newId(), itemId, null)).copy(anchor = anchor)
        if (same != null && same.anchor == anchor) return null
        lastHighlight = out.id
        highlightAt = t
        return put(out, same)
    }

    private fun write(s: Stroke, line: PageLine?, scene: Scene, going: Placed?, t: Long): Edit? {
        fun close(reach: Float) = scene.marks.filter { it.margin?.grown(reach)?.touches(s.box) == true }
            .minByOrNull { max(it.ink!!.top - s.box.bottom, s.box.top - it.ink.bottom) }
        val target = going
            ?: close(NEAR_INK)
            ?: scene.marks.filter { it.starts && it.ink == null && !it.annotation.noteOnly && it.words.any { w -> s.box.midY in (w.top - w.height)..(w.bottom + w.height) && (scene.printed == null || w.grown(NEAR_ACTIVE).touches(s.box)) } }
                .minByOrNull { p -> p.words.minOf { abs(it.midY - s.box.midY) } }
            // However long the pause: what stands this close is one thought. A gap of a line and a half starts another.
            ?: close(NEAR_NOTE)
        val old = target?.annotation
        val top: Float
        var base: Annotation
        if (old != null) {
            top = target.top
            base = old
        } else {
            val r = line?.let { article.blocks[it.block].toRoot(it.start, it.end) }
            // A scan has no lines: there the note belongs to the page.
            if (r == null && scene.printed == null) return null
            top = line?.box?.top ?: s.box.top
            base = Annotation(newId(), itemId, (if (r == null) place(TextAnchor("", "", "", 0, 0)) else at(r.first, r.last + 1)) ?: return null, color = Annotation.NOTE)
        }
        // On a printed page ink stays where it was written: it is measured from where it begins.
        if (base.ink == null) scene.printed?.let { p ->
            base = base.copy(anchor = base.anchor?.copy(pdfPage = p.page, pdfX = tenth((s.box.left - p.x) / p.scale), pdfY = tenth((s.box.top - p.y) / p.scale)))
        }
        val origin = scene.origin(base, top)
        val moved = origin.local(s)
        lastNote = base.id
        noteAt = t
        val all = base.ink?.strokes.orEmpty() + moved
        val ink = Ink(if (base.anchor?.pdfPage != null) all.maxOf { it.box.right } else base.ink?.width ?: scene.marginWidth, all)
        // It grows over the lines beside it, unless the user chose other lines.
        val follows = base.noteOnly && wide && (old == null || span(old, scene)?.count() == beside(old, top, scene))
        val lines = if (follows) base.copy(ink = ink).let { cover(it, beside(it, top, scene), scene) } else base
        return put(lines.copy(ink = ink, inkState = "pending"), old)
    }

    // ── which lines ──────────────────────────────────────────────────────────

    /** The lines of this page [a] belongs to. */
    fun span(a: Annotation, scene: Scene): IntRange? {
        val (from, to) = range(a) ?: return null
        val on = scene.lines.indices.filter { i -> root(scene.lines[i])?.let { it.first < to && from <= it.last } == true }
        return if (on.isEmpty()) null else on.first()..on.last()
    }

    /** How many lines, from [top] on, the margin ink of [a] stands beside. */
    fun beside(a: Annotation, top: Float, scene: Scene): Int {
        val bottom = a.ink?.box?.takeIf { !a.slip }?.let { scene.origin(a, top).box(it).bottom } ?: top
        // From its first line on: beside that there may be another column.
        val from = span(a, scene)?.first?.takeIf { scene.printed != null } ?: scene.lines.indexOfFirst { it.box.top >= top - 1f }
        if (from < 0) return 1
        return scene.lines.drop(from).takeWhile { it.box.top >= scene.lines[from].box.top - 1f && it.box.midY <= bottom }.size.coerceAtLeast(1)
    }

    /** [a] tied to [count] lines from where it starts, as far as the page goes. */
    fun cover(a: Annotation, count: Int, scene: Scene): Annotation {
        val first = span(a, scene)?.first ?: return a
        val from = root(scene.lines[first]) ?: return a
        val last = (min(first + count - 1, scene.lines.size - 1) downTo first).firstNotNullOfOrNull { root(scene.lines[it]) } ?: return a
        return a.copy(anchor = at(from.first, last.last + 1, a.anchor) ?: return a)
    }

    fun setCover(a: Annotation, count: Int, scene: Scene): Edit? = cover(a, count, scene).takeIf { it.anchor != a.anchor }?.let { put(it, a) }

    // ── post-its ─────────────────────────────────────────────────────────────

    /** The note a post-it on [line] belongs to: the one that starts there, the highlight around it, or a new one. */
    fun on(line: PageLine, scene: Scene): Annotation? {
        val i = scene.lines.indexOf(line)
        val here = scene.marks.filter { it.starts && span(it.annotation, scene)?.first == i }
        val r = root(line) ?: return null
        return (here.firstOrNull { it.annotation.slip } ?: here.firstOrNull { it.ink != null } ?: here.firstOrNull()
            ?: scene.marks.firstOrNull { !it.annotation.noteOnly && it.starts && span(it.annotation, scene)?.contains(i) == true })?.annotation
            ?: Annotation(newId(), itemId, at(r.first, r.last + 1) ?: return null, color = Annotation.NOTE)
    }

    /** What stands on the post-it of [a]: margin ink moves over to it, with room to go on. */
    fun slip(a: Annotation?): List<Stroke> {
        val ink = a?.ink ?: return emptyList()
        val b = ink.box ?: return emptyList()
        // A printed page is written on smaller than a post-it.
        val k = if (a.printed) min(1.4f, (Ink.SLIP - 2 * SLIP_PAD) / max(b.width, 1f)) else 1f
        return if (a.slip) ink.strokes else ink.strokes.map { it.moved(-b.left, -b.top).scaled(k).moved(SLIP_PAD, SLIP_PAD) }
    }

    /** [strokes] is all that stands on the post-it now; [old] is the note as kept, null while it is new. */
    fun slip(a: Annotation, strokes: List<Stroke>, old: Annotation?): Edit? = when {
        strokes.isNotEmpty() -> put(a.copy(anchor = a.anchor?.wordsOnly(), ink = Ink(Ink.SLIP, strokes), inkState = "pending"), old)
        old == null -> null
        a.noteOnly && a.body.isBlank() -> { remember(old.id to old); Edit.Drop(old.id) }
        else -> put(a.copy(anchor = a.anchor?.wordsOnly(), ink = null, inkState = "none"), old)
    }

    /** The mark above [a] on this page, the one it could be part of. */
    fun above(a: Annotation, scene: Scene): Annotation? {
        val me = scene.marks.firstOrNull { it.annotation.id == a.id && it.starts } ?: return null
        val at = scene.marks.indexOf(me)
        return scene.marks.filterIndexed { i, p -> p.starts && i != at && (p.top < me.top || p.top == me.top && i < at) }.maxByOrNull { it.top }?.annotation
    }

    /** Two notes that are one thought become one: [b] goes on where [a] ends. */
    fun join(a: Annotation, b: Annotation, scene: Scene): List<Edit> {
        fun top(x: Annotation) = scene.marks.firstOrNull { it.annotation.id == x.id }?.top ?: 0f
        val inks = listOfNotNull(a.ink, b.ink)
        val apart = a.ink != null && b.ink != null && a.anchor?.pdfPage != b.anchor?.pdfPage
        val slips = a.slip || b.slip || apart
        val ink = when {
            inks.isEmpty() -> null
            slips -> {
                val first = slip(a)
                val below = first.maxOfOrNull { it.box.bottom + SLIP_PAD } ?: 0f
                Ink(Ink.SLIP, first + slip(b).let { l -> val up = l.minOfOrNull { it.box.top } ?: 0f; l.map { it.moved(0f, below + SLIP_PAD - up) } })
            }
            a.ink == null || b.ink == null -> inks[0].let { k -> if (b.printed || a.ink != null) k else k.copy(strokes = k.strokes.map { it.moved(0f, top(b) - top(a)) }) }
            a.printed -> Ink(inks[0].width, a.ink.strokes + b.ink.strokes.map { it.moved(b.anchor!!.pdfX - a.anchor!!.pdfX, b.anchor.pdfY - a.anchor.pdfY) })
            else -> Ink(inks[0].width, a.ink.strokes + b.ink.strokes.map { it.moved(0f, top(b) - top(a)) })
        }
        // Read already, both of them: keep the words. Otherwise Pawn reads the whole again.
        val read = listOf(a, b).all { it.ink == null || it.body.isNotBlank() }
        val body = listOf(a, b).filter { read || it.ink == null }.map { it.body.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        val lines = span(a, scene)?.let { x -> span(b, scene)?.let { y -> max(x.last, y.last) - x.first + 1 } }
        val wide = if (a.noteOnly && lines != null) cover(a, lines, scene) else a
        val from = if (slips) null else (if (a.printed) a else b).anchor?.takeIf { it.pdfPage != null }
        val out = wide.copy(anchor = wide.anchor?.wordsOnly()?.let { if (from == null) it else it.copy(pdfPage = from.pdfPage, pdfX = from.pdfX, pdfY = from.pdfY) })
            .copy(ink = ink, body = body, inkState = if (ink == null) "none" else if (body.isNotEmpty()) "done" else "pending")
        remember(a.id to a, b.id to b)
        return listOf(Edit.Put(out), Edit.Drop(b.id))
    }

    private fun root(l: PageLine): IntRange? = article.blocks[l.block].toRoot(l.start, l.end)

    /** Wipes the strokes [path] crosses, and highlights rubbed along their words. */
    fun erase(path: Stroke, scene: Scene): List<Edit> = Sweep(scene).also { it.over(path) }.done()

    /**
     * One go of the eraser, from pen down to pen up. It says what is gone while the pen still moves; [done] makes it
     * count. The parts given to [over] share their end points, so no gap is left between them.
     */
    inner class Sweep(private val scene: Scene) {
        private val gone = HashMap<String, MutableSet<Int>>()
        private val rubbed = HashSet<String>()
        private var path: Box? = null

        /** Where the page changed under this part of the way, or null. */
        fun over(part: Stroke): Box? {
            val all = path?.join(part.box) ?: part.box
            path = all
            var changed: Box? = null
            for (p in scene.marks) if (wipes(p, part) || rubs(p, all)) (listOfNotNull(p.ink) + p.words).forEach { changed = changed?.join(it) ?: it }
            return changed
        }

        /** What the marks become, so far. */
        val edits: List<Edit> get() = changes().map { it.first }

        fun done(): List<Edit> = changes().let { all ->
            if (all.isNotEmpty()) remember(*all.map { (_, old) -> old.id to old }.toTypedArray())
            all.map { it.first }
        }

        private fun wipes(p: Placed, part: Stroke): Boolean {
            val ink = p.annotation.ink ?: return false
            if (p.margin?.grown(ERASER)?.touches(part.box) != true) return false
            val from = scene.origin(p.annotation, p.top)
            val local = from.local(part)
            val out = gone.getOrPut(p.annotation.id) { HashSet() }
            val before = out.size
            ink.strokes.forEachIndexed { i, s ->
                if (i !in out && s.crossed(local, ERASER / from.scale)) out += i
            }
            return out.size > before
        }

        private fun rubs(p: Placed, all: Box): Boolean {
            val a = p.annotation
            if (a.noteOnly || a.id in rubbed || gone[a.id]?.isNotEmpty() == true) return false
            val hit = p.words.any { w -> all.touches(w) && min(all.right, w.right) - max(all.left, w.left) >= min(14f, w.width * 0.6f) }
            return hit && rubbed.add(a.id)
        }

        private fun changes(): List<Pair<Edit, Annotation>> = scene.marks.mapNotNull { p ->
            val a = p.annotation
            val ink = a.ink
            val out = gone[a.id].orEmpty()
            when {
                // Strokes and words in one go: only the strokes, a note must not take its highlight along.
                ink != null && out.isNotEmpty() -> {
                    val left = ink.strokes.filterIndexed { i, _ -> i !in out }
                    if (left.isNotEmpty()) Edit.Put(a.copy(ink = ink.copy(strokes = left), inkState = "pending"))
                    else if (a.noteOnly) Edit.Drop(a.id)
                    else Edit.Put(a.copy(anchor = a.anchor?.wordsOnly(), ink = null, inkState = "none"))
                }
                a.id !in rubbed -> null
                ink != null || a.body.isNotBlank() -> Edit.Put(a.copy(color = Annotation.NOTE))
                else -> Edit.Drop(a.id)
            }?.let { it to a }
        }
    }

    /** Takes the last action back, whole. */
    fun undo(): List<Edit> {
        noteAt = 0
        return (if (undo.isEmpty()) emptyList() else undo.removeAt(undo.size - 1)).map { (id, before) -> if (before == null) Edit.Drop(id) else Edit.Put(before) }
    }

    private fun tenth(v: Float) = (v * 10).roundToInt() / 10f
    private fun range(a: Annotation): Pair<Int, Int>? = a.anchor?.let { Anchoring.locate(article.text, it) }?.let { it.start to it.end }
    private fun blankBetween(from: Int, to: Int) = to in from..(from + 2) && article.text.substring(from, to).all(::isSpace)

    private fun put(new: Annotation, old: Annotation?): Edit { remember(new.id to old); return Edit.Put(new) }
    private fun remember(vararg before: Pair<String, Annotation?>) {
        undo.addLast(before.toList())
        if (undo.size > 50) undo.removeAt(0)
    }

    companion object {
        /** While the pen pauses no longer than this, strokes a little further off still belong to the same note. */
        const val PAUSE_MS = 2_500L
        const val CONTINUE_MS = 8_000L
        const val ERASER = 7f
        private const val NEAR_INK = 12f
        private const val NEAR_NOTE = 36f
        private const val NEAR_ACTIVE = 60f
        private const val SLIP_PAD = 16f
    }
}
