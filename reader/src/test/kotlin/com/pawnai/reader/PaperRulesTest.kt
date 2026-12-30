package com.pawnai.reader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keeps the reader on paper (ui/paper): what glows, slides or scrolls elsewhere only smears on e-ink. */
class PaperRulesTest {
    private val root = listOf("src/main/kotlin", "reader/src/main/kotlin").map(::File).first { it.isDirectory }

    private fun check(rules: Map<String, Regex>, files: (File) -> Boolean) {
        val broken = root.walk().filter { it.extension == "kt" && files(it) }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val code = line.trim().takeUnless { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") } ?: return@mapIndexedNotNull null
                rules.entries.firstOrNull { it.value.containsMatchIn(code) }?.let { "${f.name}:${i + 1}: ${it.key}: ${code.take(90)}" }
            }
        }.toList()
        assertEquals("", broken.joinToString("\n"))
    }

    @Test fun `nothing moves, scrolls or comes from Material`() = check(
        mapOf(
            "Material (use the Paper… parts)" to Regex("""androidx\.compose\.material"""),
            "animation" to Regex("""androidx\.compose\.animation|animate\w*AsState"""),
            "scrolling (turn pages)" to Regex("""\b(verticalScroll|horizontalScroll|LazyColumn|LazyRow|LazyVerticalGrid)\b"""),
        ),
    ) { true }

    @Test fun `screens use the paper parts`() = check(
        mapOf(
            "own shape" to Regex("""\b(RoundedCornerShape|CircleShape|CutCornerShape)\b"""),
            "own text size" to Regex("""\b[\d.]+\.sp\b"""),
            "own colour" to Regex("""\bColor\(0x|\bColor\.\w+"""),
            "bare text" to Regex("""\bBasicText(Field)?\("""),
        ),
    ) { it.parentFile.name == "ui" || it.name == "MainActivity.kt" }

    @Test fun `nothing private is logged`() = check(mapOf("log" to Regex("""\b(println|printStackTrace)\b|\bLog\.[vdie]\("""))) { true }
}
