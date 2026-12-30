package com.pawnai.reader.ui.paper

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.reader.R

/** The HUD (assistant app, ui/hud) printed on paper: its shapes and faces, black on white, hatching for glow. */
object Paper {
    val Sheet = Color(0xFFFFFFFF)
    val Ink = Color(0xFF000000)
    /** Second voice: explanations, meta lines. Dark enough for sixteen greys. */
    val Ash = Color(0xFF4A4A4A)
    /** Hairlines and halftone. */
    val Mist = Color(0xFFB0B0B0)
}

@OptIn(ExperimentalTextApi::class)
private fun variable(font: Int, w: Int) = Font(font, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val Mono: FontFamily = FontFamily(listOf(450, 700).map { variable(R.font.jetbrains_mono, it) })
val Sign: FontFamily = FontFamily(Font(R.font.share_tech_mono))
val Display: FontFamily = FontFamily(listOf(600, 800).map { variable(R.font.orbitron, it) })
val Read: FontFamily = FontFamily(listOf(470, 700).map { variable(R.font.literata, it) })

/** Every text in the app's own screens is one of these. The article page has its own (page/Typesetter). */
object PaperType {
    val hero = TextStyle(fontFamily = Display, fontWeight = FontWeight(800), fontSize = 34.sp, lineHeight = 42.sp, letterSpacing = 2.sp, color = Paper.Ink)
    val title = TextStyle(fontFamily = Display, fontWeight = FontWeight(800), fontSize = 17.sp, lineHeight = 23.sp, letterSpacing = 1.6.sp, color = Paper.Ink)
    /** An article's name in a list. */
    val name = TextStyle(fontFamily = Read, fontWeight = FontWeight(700), fontSize = 18.sp, lineHeight = 23.sp, color = Paper.Ink)
    val lead = TextStyle(fontFamily = Read, fontWeight = FontWeight(470), fontSize = 17.sp, lineHeight = 25.sp, color = Paper.Ink)
    val body = TextStyle(fontFamily = Mono, fontWeight = FontWeight(450), fontSize = 14.sp, lineHeight = 20.sp, color = Paper.Ink)
    val label = TextStyle(fontFamily = Sign, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 1.4.sp, color = Paper.Ink)
    val micro = TextStyle(fontFamily = Sign, fontSize = 12.sp, lineHeight = 15.sp, letterSpacing = 0.9.sp, color = Paper.Ash)
}

object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 28.dp
    /** The smallest thing a finger should have to hit. */
    val touch = 48.dp
}

val SmallCut = CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp)
val Cut = CutCornerShape(topEnd = 12.dp, bottomStart = 12.dp)
val LargeCut = CutCornerShape(topEnd = 20.dp, bottomStart = 20.dp)
