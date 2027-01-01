package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.phonebridge.MapBlocks
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudTinyShape
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.PawnMono
import com.pawnai.assistant.ui.insights.ChatMap
import com.pawnai.assistant.ui.pawn.Block
import com.pawnai.assistant.ui.pawn.splitBlocks

/**
 * The small markdown the agent writes for the screen: headings, bullets, **bold**, `code`, code fences,
 * links (see [openLink]), tables (rows as "a · b · c"), and `pawn-block` map fences (drawn as a small map, see [ChatMap]).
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
    val context = LocalContext.current
    val inline = remember(context) { { s: String -> inlineText(s) { openLink(context, it) } } }
    when (b) {
        is Block.Heading -> HudText(remember(b) { inline(b.text) }, modifier, color = Pawn.Cyan, style = if (b.level <= 1) HudType.lead else HudType.body)
        is Block.Para -> HudText(remember(b) { inline(b.text) }, modifier, color = color)
        is Block.Item -> HudText(remember(b) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = Pawn.Cyan)) { append(if (b.marker == "•") "› " else "${b.marker} ") }
                    append(inline(b.text))
                }
            }, modifier, color = color)
        is Block.Code -> {
            val map = if (b.lang == "pawn-block") remember(b) { MapBlocks.parse(b.text) } else null
            if (map != null) ChatMap(map, modifier.padding(vertical = 4.dp))
            else HudText(b.text, modifier.fillMaxWidth().background(Pawn.Well, HudTinyShape)
                    .horizontalScroll(rememberScrollState()).padding(8.dp), color = Pawn.Speak, softWrap = false, style = HudType.small)
        }
        is Block.Table -> Column(modifier) {
            b.rows.forEachIndexed { i, r ->
                HudText(remember(r) { inline(r.joinToString("  ·  ")) }, color = if (i == 0 && b.rows.size > 1) Pawn.Cyan else color, style = HudType.small)
            }
        }
    }
}

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)]\\(([^)\\s]+)[^)]*\\)")

private fun inlineText(s: String, open: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    var i = 0
    for (m in INLINE.findAll(s)) {
        append(s.substring(i, m.range.first))
        when {
            m.groupValues[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Pawn.Hot)) { append(m.groupValues[1]) }
            m.groupValues[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = PawnMono, color = Pawn.Speak, background = Pawn.Well)) { append(m.groupValues[2]) }
            else -> {
                val url = m.groupValues[4]
                val style = TextLinkStyles(SpanStyle(color = Pawn.Cyan, textDecoration = TextDecoration.Underline))
                withLink(LinkAnnotation.Clickable(url, style) { open(url) }) { append(m.groupValues[3]) }
            }
        }
        i = m.range.last + 1
    }
    append(s.substring(i))
}
