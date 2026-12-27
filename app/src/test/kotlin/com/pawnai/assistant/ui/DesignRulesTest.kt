package com.pawnai.assistant.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Keeps the app on one design system (ui/hud): shapes, sizes, colours and widgets come from there, so a
 * screen cannot drift back to Material looks or a one-off font size. docs/DESIGN.md says what to use instead.
 */
class DesignRulesTest {
    private val rules = mapOf(
        "Material widget (use the Hud… one)" to Regex("""androidx\.compose\.material3?\."""),
        "own shape (use HudSmallShape, HudShape, HudLargeShape, HudTinyShape)" to Regex("""\b(RoundedCornerShape|CircleShape|CutCornerShape)\b"""),
        "own text size (use a HudType style)" to Regex("""\b[\d.]+\.sp\b"""),
        "own colour (use Pawn.…)" to Regex("""\bColor\(0x|\bColor\.(White|Black|Red|Green|Blue|Gray|Cyan|Magenta|Yellow)\b"""),
        "bare text (use HudText)" to Regex("""\bBasicText\("""),
        "glyph as an icon (use HudIcons)" to Regex("""["'][^"']*[⏮⏭⏸▶■●✕⚙🔊🔇🎧🎙▲▼▾▸▴⌕‹⚠][^"']*["']"""),
    )

    @Test fun `screens use the design system`() {
        val root = listOf("src/main/kotlin", "app/src/main/kotlin").map(::File).first { it.isDirectory }
        val broken = root.walk()
            .filter { it.extension == "kt" && "/ui/hud/" !in it.path }
            // Replaced by ui/player.
            .filterNot { it.name in setOf("LibraryTab.kt", "PlayerScreen.kt", "NowPlayingBar.kt") }
            .filter { f -> f.useLines { l -> l.any { it.startsWith("import androidx.compose.ui") } } }
            .flatMap { f ->
                f.readLines().mapIndexedNotNull { i, line ->
                    val code = line.trim().takeUnless { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") } ?: return@mapIndexedNotNull null
                    rules.entries.firstOrNull { it.value.containsMatchIn(code) }?.let { "${f.name}:${i + 1}: ${it.key}: ${code.take(90)}" }
                }
            }.toList()
        assertEquals("", broken.joinToString("\n"))
    }
}
