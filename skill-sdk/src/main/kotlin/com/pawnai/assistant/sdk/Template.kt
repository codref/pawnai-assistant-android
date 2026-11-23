package com.pawnai.assistant.sdk

/** A compiled phrase template (see [IntentSpec] for the syntax). */
internal class Template private constructor(
    val source: String,
    val regex: Regex,
    val slotNames: List<String>,
    /** Literal characters a full match must contain: more = more specific. */
    val specificity: Int,
    /** Every concrete wording, for fuzzy matching. Only for slot-free templates. */
    val variants: List<String>,
) {
    private sealed interface Node {
        data class Lit(val words: List<String>) : Node
        data class Slot(val name: String) : Node
        data class Group(val alternatives: List<List<Node>>, val optional: Boolean) : Node
    }

    private class Parser(val src: String, val spec: IntentSpec) {
        var i = 0
        val slots = mutableListOf<String>()

        fun parseSeq(stop: Set<Char>): List<Node> {
            val nodes = mutableListOf<Node>()
            while (i < src.length && src[i] !in stop) {
                when (val c = src[i]) {
                    ' ' -> i++
                    '[', '(' -> {
                        i++
                        val close = if (c == '[') ']' else ')'
                        val alts = mutableListOf(parseSeq(setOf('|', close)))
                        while (i < src.length && src[i] == '|') { i++; alts += parseSeq(setOf('|', close)) }
                        require(i < src.length && src[i] == close) { err("missing '$close'") }
                        i++
                        nodes += Node.Group(alts, optional = c == '[')
                    }
                    '{' -> {
                        val end = src.indexOf('}', i)
                        require(end > i) { err("missing '}'") }
                        val name = src.substring(i + 1, end)
                        require(spec.slot(name) != null) { err("unknown slot {$name}") }
                        require(name !in slots) { err("slot {$name} used twice") }
                        slots += name
                        nodes += Node.Slot(name)
                        i = end + 1
                    }
                    ']', ')', '|', '}' -> error(err("unexpected '$c'"))
                    else -> {
                        val start = i
                        while (i < src.length && src[i] !in " [](){}|") i++
                        val words = Text.normalize(src.substring(start, i)).split(' ').filter { it.isNotEmpty() }
                        if (words.isNotEmpty()) nodes += Node.Lit(words)
                    }
                }
            }
            return nodes
        }

        fun err(msg: String) = "Template \"$src\" in ${spec.id}: $msg at $i"
    }

    companion object {
        private const val MAX_VARIANTS = 128

        fun parse(source: String, spec: IntentSpec): Template {
            val p = Parser(source, spec)
            val nodes = p.parseSeq(emptySet())
            require(nodes.isNotEmpty()) { p.err("empty template") }
            val missing = spec.slots.filter { it.required && it.name !in p.slots }
            require(missing.isEmpty()) { p.err("required slot(s) ${missing.map { it.name }} not in template") }
            val regex = Regex("^" + nodes.joinToString("") { it.regex() } + "$")
            val variants = if (p.slots.isEmpty()) expand(nodes).map { it.joinToString(" ") }.distinct() else emptyList()
            return Template(source, regex, p.slots.toList(), nodes.sumOf { it.specificity() }, variants)
        }

        // Every element consumes its own trailing space; the input gets one appended.
        private fun Node.regex(): String = when (this) {
            is Node.Lit -> words.joinToString("") { Regex.escape(it) + " " }
            is Node.Slot -> "(?<$name>\\S.*? )"
            is Node.Group -> "(?:" + alternatives.joinToString("|") { alt -> alt.joinToString("") { it.regex() } } +
                ")" + if (optional) "?" else ""
        }

        private fun Node.specificity(): Int = when (this) {
            is Node.Lit -> words.sumOf { it.length }
            is Node.Slot -> 0
            is Node.Group -> if (optional) 0 else alternatives.minOf { alt -> alt.sumOf { it.specificity() } }
        }

        private fun expand(nodes: List<Node>): List<List<String>> {
            var acc = listOf(emptyList<String>())
            for (n in nodes) {
                val options: List<List<String>> = when (n) {
                    is Node.Lit -> listOf(n.words)
                    is Node.Slot -> error("unreachable")
                    is Node.Group -> n.alternatives.flatMap { expand(it) } + if (n.optional) listOf(emptyList()) else emptyList()
                }
                acc = acc.flatMap { prefix -> options.map { prefix + it } }.take(MAX_VARIANTS)
            }
            return acc.filter { it.isNotEmpty() }
        }
    }
}
