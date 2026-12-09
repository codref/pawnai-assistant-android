package com.pawnai.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.phonebridge.ChatSegment
import com.pawnai.assistant.phonebridge.MapBlocks
import com.pawnai.assistant.ui.insights.ChatMap

/**
 * The small markdown the agent writes for the screen: headings, bullets, **bold**, `code`, and
 * table rows (shown as "a · b · c"), and `pawn-block` map fences (drawn as a small map, see [ChatMap]).
 * Anything else is plain text.
 */
@Composable
fun MarkdownLite(md: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (seg in MapBlocks.split(md)) when (seg) {
            is ChatSegment.Text -> Lines(seg.md)
            is ChatSegment.Map -> ChatMap(seg.block, Modifier.padding(vertical = 4.dp))
        }
    }
}

@Composable
private fun Lines(md: String) {
    run {
        md.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.forEach { raw ->
            val line = raw.trim()
            when {
                Regex("^\\|?\\s*:?-{3,}").containsMatchIn(line) -> {} // table separator
                line.startsWith("#") -> Text(inline(line.trimStart('#').trim()), color = Pawn.Cyan, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                line.startsWith("|") -> Text(
                    inline(line.trim('|').split('|').joinToString("  ·  ") { it.trim() }),
                    color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
                Regex("^([-*+•]|\\d+[.)])\\s+").containsMatchIn(line) -> Text(
                    buildAnnotatedString { append("•  "); append(inline(line.replace(Regex("^([-*+•]|\\d+[.)])\\s+"), ""))) },
                    color = Pawn.Text, fontSize = 13.sp,
                )
                else -> Text(inline(line), color = Pawn.Text, fontSize = 13.sp)
            }
        }
    }
}

private fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    val re = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)]\\([^)]+\\)")
    for (m in re.findAll(s)) {
        append(s.substring(i, m.range.first))
        when {
            m.groupValues[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.groupValues[1]) }
            m.groupValues[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(m.groupValues[2]) }
            else -> append(m.groupValues[3])
        }
        i = m.range.last + 1
    }
    append(s.substring(i))
}
