package com.pawnai.assistant.testkit

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillRegistry
import org.junit.Assert.fail

/**
 * Utterance fixtures, one per line:
 *
 * ```
 * # lang | utterance                  | intent    | slots
 * it     | metti un timer di 5 minuti | timer.set | duration=300
 * en     | what's the weather         | -
 * ```
 *
 * `-` means "must not match". Slots not listed are not checked. The same files can later be run
 * against the on-device LLM to measure tool-selection accuracy.
 */
data class Fixture(val line: Int, val lang: Lang, val utterance: String, val intent: String?, val slots: Map<String, String>)

object Fixtures {
    fun parse(text: String): List<Fixture> = text.lines().mapIndexedNotNull { idx, raw ->
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty()) return@mapIndexedNotNull null
        val cols = line.split('|').map { it.trim() }
        require(cols.size >= 3) { "Fixture line ${idx + 1}: expected 'lang | utterance | intent [| slots]'" }
        val slots = cols.getOrNull(3).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        Fixture(idx + 1, Lang.of(cols[0]), cols[1], cols[2].takeIf { it != "-" }, slots)
    }

    /** A classpath resource as text (contracts, recorded replies). */
    fun text(path: String): String = (Fixtures::class.java.classLoader.getResourceAsStream(path)
        ?: error("Resource '$path' not found")).bufferedReader().use { it.readText() }

    fun resource(path: String): List<Fixture> {
        val stream = Fixtures::class.java.classLoader.getResourceAsStream(path)
            ?: error("Fixture resource '$path' not found")
        return parse(stream.bufferedReader().readText())
    }

    /** Run every fixture through the fast path and fail with one readable report. */
    fun assertFastPath(skills: List<Skill>, fixtures: List<Fixture>) {
        require(fixtures.isNotEmpty()) { "No fixtures" }
        val matcher = SkillRegistry(skills).matcher
        val failures = fixtures.mapNotNull { f ->
            val m = matcher.match(f.utterance, f.lang)
            val got = m?.intent?.id
            when {
                got != f.intent -> "  line ${f.line} [${f.lang.code}] \"${f.utterance}\": expected ${f.intent ?: "-"}, got ${got ?: "-"}" +
                    (m?.let { " (via \"${it.template}\")" } ?: "")
                else -> f.slots.entries.firstOrNull { (k, v) -> m?.slots?.get(k)?.toString() != v }?.let { (k, v) ->
                    "  line ${f.line} [${f.lang.code}] \"${f.utterance}\": slot $k expected $v, got ${m?.slots?.get(k)}"
                }
            }
        }
        if (failures.isNotEmpty()) fail("${failures.size}/${fixtures.size} fixtures failed:\n" + failures.joinToString("\n"))
    }
}
