package com.pawnai.reader.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A mark as it stands on the visible page, in dp. */
data class Placed(
    val annotation: Annotation,
    /** Top of the passage's first line: what its ink is measured from. */
    val top: Float,
    /** The highlighted words, one box per line on this page. */
    val words: List<Box>,
    /** Where its ink is drawn; for a post-it, its chip. */
    val ink: Box?,
    /** False on a page where a highlight only goes on: its notes live where it starts. */
    val starts: Boolean = true,
) {
    val slip: Boolean get() = annotation.ink?.slip == true
    /** Handwriting in the margin itself. */
    val margin: Box? get() = ink.takeIf { !slip }
}

/** The visible page. */
class Scene(
    val lines: List<PageLine>,
    val text: Box,
    val marginLeft: Float,
    val marginWidth: Float,
    val marks: List<Placed>,
) {
    val marginRight: Boolean get() = marginLeft >= text.right
}

sealed interface Edit {
    data class Put(val annotation: Annotation) : Edit
    data class Drop(val id: String) : Edit
}

/** Turns pen and eraser into edits of an article's marks, and can take the last ones back. */
class Marker(private val article: Article, private val itemId: String, private val now: () -> Long, private val newId: () -> String) {
    private var lastHighlight = ""
    private var highlightAt = 0L
    private var lastNote = ""
    private var noteAt = 0L
    /** What each action changed, as it was before. One action may touch several notes. */
    private val undo = ArrayDeque<List<Pair<String, Annotation?>>>()
    /** A margin note belongs to all the lines it is written beside, not only to the first. */
    var wide = true

    val canUndo: Boolean get() = undo.isNotEmpty()

    /** [writeOnly]: the user asked for handwriting only, so an underline is just a line. */
    fun stroke(s: Stroke, scene: Scene, writeOnly: Boolean = false): Edit? {
        val t = now()
        val going = scene.marks.firstOrNull { it.annotation.id == lastNote && it.ink != null }
            ?.takeIf { t - noteAt < PAUSE_MS && it.margin?.grown(NEAR_ACTIVE)?.touches(s.box) == true }
        return when (val m = Recognizer(scene.lines, scene.text, scene.marginRight).read(s, writeOnly || going != null)) {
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
        val anchor = TextAnchor.at(article.text, start, end) ?: return null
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
            ?: scene.marks.filter { it.starts && it.ink == null && !it.annotation.noteOnly && it.words.any { w -> s.box.midY in (w.top - w.height)..(w.bottom + w.height) } }
                .minByOrNull { p -> p.words.minOf { abs(it.midY - s.box.midY) } }
            // However long the pause: what stands this close is one thought. A gap of a line and a half starts another.
            ?: close(NEAR_NOTE)
        val old = target?.annotation
        val top: Float
        val base: Annotation
        if (old != null) {
            top = target.top
            base = old
        } else {
            val l = line ?: return null
            val r = article.blocks[l.block].toRoot(l.start, l.end) ?: return null
            top = l.box.top
            base = Annotation(newId(), itemId, TextAnchor.at(article.text, r.first, r.last + 1) ?: return null, color = Annotation.NOTE)
        }
        val moved = s.moved(-scene.marginLeft, -top)
        lastNote = base.id
        noteAt = t
        val ink = Ink(base.ink?.width ?: scene.marginWidth, base.ink?.strokes.orEmpty() + moved)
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
        val bottom = top + (a.ink?.takeIf { !it.slip }?.box?.bottom ?: 0f)
        return scene.lines.count { it.box.top >= top - 1f && it.box.midY <= bottom }.coerceAtLeast(1)
    }

    /** [a] tied to [count] lines from where it starts, as far as the page goes. */
    fun cover(a: Annotation, count: Int, scene: Scene): Annotation {
        val first = span(a, scene)?.first ?: return a
        val from = root(scene.lines[first]) ?: return a
        val last = (min(first + count - 1, scene.lines.size - 1) downTo first).firstNotNullOfOrNull { root(scene.lines[it]) } ?: return a
        return a.copy(anchor = TextAnchor.at(article.text, from.first, last.last + 1) ?: return a)
    }

    fun setCover(a: Annotation, count: Int, scene: Scene): Edit? = cover(a, count, scene).takeIf { it.anchor != a.anchor }?.let { put(it, a) }

    // ── post-its ─────────────────────────────────────────────────────────────

    /** The note a post-it on [line] belongs to: the one that starts there, the highlight around it, or a new one. */
    fun on(line: PageLine, scene: Scene): Annotation? {
        val i = scene.lines.indexOf(line)
        val here = scene.marks.filter { it.starts && span(it.annotation, scene)?.first == i }
        val r = root(line) ?: return null
        return (here.firstOrNull { it.slip } ?: here.firstOrNull { it.ink != null } ?: here.firstOrNull()
            ?: scene.marks.firstOrNull { !it.annotation.noteOnly && it.starts && span(it.annotation, scene)?.contains(i) == true })?.annotation
            ?: Annotation(newId(), itemId, TextAnchor.at(article.text, r.first, r.last + 1) ?: return null, color = Annotation.NOTE)
    }

    /** What stands on the post-it of [a]: margin ink moves over to it, with room to go on. */
    fun slip(a: Annotation?): List<Stroke> {
        val ink = a?.ink ?: return emptyList()
        val b = ink.box ?: return emptyList()
        return if (ink.slip) ink.strokes else ink.strokes.map { it.moved(SLIP_PAD - b.left, SLIP_PAD - b.top) }
    }

    /** [strokes] is all that stands on the post-it now; [old] is the note as kept, null while it is new. */
    fun slip(a: Annotation, strokes: List<Stroke>, old: Annotation?): Edit? = when {
        strokes.isNotEmpty() -> put(a.copy(ink = Ink(Ink.SLIP, strokes), inkState = "pending"), old)
        old == null -> null
        a.noteOnly && a.body.isBlank() -> { remember(old.id to old); Edit.Drop(old.id) }
        else -> put(a.copy(ink = null, inkState = "none"), old)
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
        val ink = when {
            inks.isEmpty() -> null
            inks.any { it.slip } -> {
                val first = slip(a)
                val below = first.maxOfOrNull { it.box.bottom + SLIP_PAD } ?: 0f
                Ink(Ink.SLIP, first + slip(b).let { l -> val up = l.minOfOrNull { it.box.top } ?: 0f; l.map { it.moved(0f, below + SLIP_PAD - up) } })
            }
            else -> Ink(inks[0].width, a.ink?.strokes.orEmpty() + b.ink?.strokes.orEmpty().map { it.moved(0f, top(b) - top(a)) })
        }
        // Read already, both of them: keep the words. Otherwise Pawn reads the whole again.
        val read = listOf(a, b).all { it.ink == null || it.body.isNotBlank() }
        val body = listOf(a, b).filter { read || it.ink == null }.map { it.body.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        val lines = span(a, scene)?.let { x -> span(b, scene)?.let { y -> max(x.last, y.last) - x.first + 1 } }
        val out = (if (a.noteOnly && lines != null) cover(a, lines, scene) else a)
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
            val local = part.moved(-scene.marginLeft, -p.top)
            val out = gone.getOrPut(p.annotation.id) { HashSet() }
            val before = out.size
            ink.strokes.forEachIndexed { i, s ->
                if (i !in out && s.crossed(local, ERASER)) out += i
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
                    else Edit.Put(a.copy(ink = null, inkState = "none"))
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
