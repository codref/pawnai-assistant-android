package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.phonebridge.MapBlocks
import com.pawnai.assistant.ui.insights.ChatMap
import com.pawnai.assistant.ui.pawn.Block
import com.pawnai.assistant.ui.pawn.splitBlocks

/**
 * The small markdown the agent writes for the screen: headings, bullets, **bold**, `code`, code fences,
 * tables (rows as "a · b · c"), and `pawn-block` map fences (drawn as a small map, see [ChatMap]).
 * Parsed once per text ([splitBlocks]), not on every recomposition.
 */
@Composable
fun MarkdownLite(md: String, modifier: Modifier = Modifier, color: Color = Pawn.Text) {
    val blocks = remember(md) { splitBlocks(md) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (b in blocks) BlockView(b, color)
    }
}

/** One [Block], styled for the HUD. */
@Composable
fun BlockView(b: Block, color: Color = Pawn.Text, modifier: Modifier = Modifier) {
    when (b) {
        is Block.Heading -> Text(
            remember(b) { inline(b.text) }, modifier, color = Pawn.Cyan, fontFamily = PawnDisplay,
            fontSize = if (b.level <= 1) 16.sp else 14.sp, letterSpacing = 1.5.sp,
        )
        is Block.Para -> Text(remember(b) { inline(b.text) }, modifier, color = color, fontSize = 13.sp, lineHeight = 19.sp)
        is Block.Item -> Text(
            remember(b) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = Pawn.Cyan)) { append(if (b.marker == "•") "▸ " else "${b.marker} ") }
                    append(inline(b.text))
                }
            },
            modifier, color = color, fontSize = 13.sp, lineHeight = 19.sp,
        )
        is Block.Code -> {
            val map = if (b.lang == "pawn-block") remember(b) { MapBlocks.parse(b.text) } else null
            if (map != null) ChatMap(map, modifier.padding(vertical = 4.dp))
            else Text(
                b.text, modifier.fillMaxWidth().background(Pawn.Well, HudTinyShape)
                    .horizontalScroll(rememberScrollState()).padding(8.dp),
                color = Pawn.Speak, fontFamily = PawnMono, fontSize = 12.sp, lineHeight = 17.sp, softWrap = false,
            )
        }
        is Block.Table -> Column(modifier) {
            b.rows.forEachIndexed { i, r ->
                Text(
                    remember(r) { inline(r.joinToString("  ·  ")) },
                    color = if (i == 0 && b.rows.size > 1) Pawn.Cyan else color,
                    fontFamily = PawnMono, fontSize = 12.sp,
                )
            }
        }
    }
}

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)]\\([^)]+\\)")

private fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    for (m in INLINE.findAll(s)) {
        append(s.substring(i, m.range.first))
        when {
            m.groupValues[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White)) { append(m.groupValues[1]) }
            m.groupValues[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = PawnMono, color = Pawn.Speak, background = Pawn.Well)) { append(m.groupValues[2]) }
            else -> withStyle(SpanStyle(color = Pawn.Cyan)) { append(m.groupValues[3]) }
        }
        i = m.range.last + 1
    }
    append(s.substring(i))
}
