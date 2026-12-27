package com.pawnai.assistant.ui.hud

import android.provider.Settings
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.R

/** The palette, shared with the Linux HUD (pawnai-assistant/ui/src/styles/tokens.css). */
object Pawn {
    val Void = Color(0xFF05080C)
    val Panel = Color(0xCC0A1218)
    /** [Panel] without the glass, for what floats over other content (menus, sheets). */
    val Deck = Color(0xFF0A1218)
    /** Sunken background for meters and fields. */
    val Well = Color(0xFF061018)
    val Line = Color(0xFF12303A)
    val Cyan = Color(0xFF3DE7FF)
    val CyanDim = Color(0xFF1A6A78)
    val Amber = Color(0xFFFFB020)
    val Fault = Color(0xFFFF3D6E)
    val Think = Color(0xFFC77DFF)
    val Speak = Color(0xFF7DFFB0)
    val Rec = Color(0xFFFF2D55)
    val Text = Color(0xFFC8E8EF)
    val Muted = Color(0xFF7B9CA7)
    /** Hottest highlight: a flash, a bold word. */
    val Hot = Color(0xFFF2FDFF)
}

@OptIn(ExperimentalTextApi::class)
private fun variable(font: Int, w: Int) = Font(font, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

/** JetBrains Mono (OFL): the body face of every screen; replies, logs, meta lines. */
val PawnMono: FontFamily = FontFamily(listOf(300, 400, 500, 600, 700).map { variable(R.font.jetbrains_mono, it) })

/** Share Tech Mono (OFL): labels and chips, the squared "terminal sign" face. */
val PawnSign: FontFamily = FontFamily(Font(R.font.share_tech_mono))

/** Orbitron (OFL): titles and big numbers, as on the Linux HUD. */
val PawnDisplay: FontFamily = FontFamily(listOf(500, 700, 900).map { variable(R.font.orbitron, it) })

/** The type scale. Every text in the app is one of these eight. */
object HudType {
    /** A countdown, a clock. */
    val hero = TextStyle(fontFamily = PawnDisplay, fontWeight = FontWeight.Bold, fontSize = 38.sp, letterSpacing = 1.sp)
    /** The name of a page's main thing: a track, an album. */
    val display = TextStyle(fontFamily = PawnDisplay, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 0.5.sp)
    /** A page or sheet title. */
    val title = TextStyle(fontFamily = PawnDisplay, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 2.sp)
    /** What is being said right now; a row's first line when it matters. */
    val lead = TextStyle(fontFamily = PawnMono, fontSize = 16.sp, lineHeight = 23.sp)
    val body = TextStyle(fontFamily = PawnMono, fontSize = 14.sp, lineHeight = 20.sp)
    val small = TextStyle(fontFamily = PawnMono, fontSize = 12.sp, lineHeight = 17.sp)
    /** Uppercase labels, buttons, chips. */
    val label = TextStyle(fontFamily = PawnSign, fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = 1.6.sp)
    val micro = TextStyle(fontFamily = PawnSign, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 1.sp)
}

/** Spacing, in steps of four. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    /** The smallest thing a finger should have to hit. */
    val touch = 48.dp
}

/** Buttons, chips, fields: clipped top-left and bottom-right. */
val HudSmallShape = CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp)
/** Cards and rows: clipped top-right and bottom-left. */
val HudShape = CutCornerShape(topEnd = 10.dp, bottomStart = 10.dp)
/** Sheets, dialogs, covers. */
val HudLargeShape = CutCornerShape(topEnd = 14.dp, bottomStart = 14.dp)
/** The assistant overlay, rising from the bottom edge. */
val HudOverlayShape = CutCornerShape(topStart = 18.dp)
/** For dots and cells under ~12 dp: the bigger cuts would eat the whole box. */
val HudTinyShape = CutCornerShape(topStart = 2.dp, bottomEnd = 2.dp)

/**
 * False while nothing should move: the content is composed but not on screen (a pager page kept ready
 * beside the current one), or the system's animations are off. Continuous animations (the core's clock,
 * blinks, live waveforms, the spectrum) hold still then.
 */
val LocalMotion = compositionLocalOf { true }

@Composable
fun PawnTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val motion = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    // Material is only the engine under a few HUD parts (sheets, semantics): dress it so nothing leaks through.
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pawn.Cyan, onPrimary = Pawn.Void, secondary = Pawn.Amber, tertiary = Pawn.Speak,
            background = Pawn.Void, onBackground = Pawn.Text, surface = Pawn.Void, onSurface = Pawn.Text,
            surfaceVariant = Pawn.Panel, onSurfaceVariant = Pawn.Muted, outline = Pawn.CyanDim, error = Pawn.Fault,
        ),
        typography = Typography(bodyLarge = HudType.body, bodyMedium = HudType.body, bodySmall = HudType.small, labelLarge = HudType.label),
    ) {
        CompositionLocalProvider(
            LocalMotion provides motion,
            LocalTextSelectionColors provides TextSelectionColors(Pawn.Cyan, Pawn.Cyan.copy(alpha = 0.3f)),
            content = content,
        )
    }
}
