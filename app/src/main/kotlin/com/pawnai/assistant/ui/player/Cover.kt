package com.pawnai.assistant.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pawnai.assistant.pawn
import com.pawnai.assistant.player.QueueEntry
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.ui.hud.CoverArt
import com.pawnai.assistant.ui.hud.HudShape
import com.pawnai.assistant.ui.hud.HudTinyShape
import com.pawnai.assistant.ui.hud.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What [Cover] needs to know: whose picture, where it is, what to draw without one. */
data class Art(val id: String, val url: String, val seed: String) {
    companion object {
        fun of(e: QueueEntry, absolute: (String) -> String) = Art(e.itemId, if (e.coverUrl.isEmpty()) "" else absolute(e.coverUrl), e.coverSeed)
        fun of(t: Track) = Art(t.itemId, t.coverUrl, "${t.album.ifEmpty { t.title }}|${t.artist}")
        fun of(s: Source) = Art(s.key, s.coverUrl, s.seed)
    }
}

/** Artwork in a cut-corner frame: the item's own, or the scene worked out from its name. */
@Composable
fun Cover(art: Art, modifier: Modifier = Modifier, size: Dp = 48.dp, shape: Shape = if (size < 64.dp) HudTinyShape else HudShape, edge: Color = Pawn.Line) {
    val covers = LocalContext.current.pawn.covers
    val px = with(LocalDensity.current) { size.roundToPx() }
    val scene = remember(art.seed) { CoverArt.of(art.seed) }
    Box(
        modifier.size(size).clip(shape).border(1.dp, edge, shape).drawWithCache {
            onDrawBehind { drawIntoCanvas { scene.draw(it.nativeCanvas, this.size.minDimension) } }
        },
    ) {
        if (art.url.isNotEmpty()) {
            val request = remember(art, px) { covers.request(art.id, art.url, px) }
            AsyncImage(request, null, covers.loader, Modifier.size(size), contentScale = ContentScale.Crop)
        }
    }
}

/** The colour a cover lends to its page: its strongest one, never too dark to be seen. */
@Composable
fun rememberTint(art: Art): Color {
    val covers = LocalContext.current.pawn.covers
    var tint by remember { mutableStateOf(CoverArt.of(art.seed).b) }
    LaunchedEffect(art) {
        tint = if (art.url.isEmpty()) CoverArt.of(art.seed).b
        else withContext(Dispatchers.Default) { Tint.of(covers.bitmap(art.id, art.url, art.seed, 24)) } ?: CoverArt.of(art.seed).b
    }
    val shown by animateColorAsState(tint, tween(600), label = "tint")
    return shown
}
