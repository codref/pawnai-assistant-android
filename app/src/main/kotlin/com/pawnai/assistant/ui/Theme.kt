package com.pawnai.assistant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.R

/** Palette from the Linux HUD (pawn_assistant/static/css/hud.css). */
object Pawn {
    val Void = Color(0xFF05080C)
    val Panel = Color(0xCC0A1218)
    val Cyan = Color(0xFF3DE7FF)
    val CyanDim = Color(0xFF1A6A78)
    val Amber = Color(0xFFFFB020)
    val Fault = Color(0xFFFF3D6E)
    val Think = Color(0xFFC77DFF)
    val Speak = Color(0xFF7DFFB0)
    val Text = Color(0xFFC8E8EF)
    val Muted = Color(0xFF6A8A94)
    /** Recording red (the Linux HUD `--rec`). */
    val Rec = Color(0xFFFF2D55)
    /** Sunken background for meters and fields. */
    val Well = Color(0xFF03060A)
}

@OptIn(ExperimentalTextApi::class)
private fun mono(w: Int) = Font(
    R.font.jetbrains_mono, FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w)),
)

/** JetBrains Mono (OFL): the body face of every screen; replies, logs, meta lines. */
val PawnMono: FontFamily = FontFamily(mono(300), mono(400), mono(500), mono(600), mono(700))

/** Share Tech Mono (OFL): titles, labels and HUD chips — the squared "terminal sign" face. */
val PawnDisplay: FontFamily = FontFamily(Font(R.font.share_tech_mono))

/** Mono everywhere; display styles are spaced-out Share Tech, labels uppercase-ready. */
val PawnType = Typography(
    displayLarge = TextStyle(fontFamily = PawnDisplay, fontSize = 40.sp, letterSpacing = 8.sp),
    displayMedium = TextStyle(fontFamily = PawnDisplay, fontSize = 32.sp, letterSpacing = 6.sp),
    displaySmall = TextStyle(fontFamily = PawnDisplay, fontSize = 26.sp, letterSpacing = 6.sp),
    headlineLarge = TextStyle(fontFamily = PawnDisplay, fontSize = 24.sp, letterSpacing = 5.sp),
    headlineMedium = TextStyle(fontFamily = PawnDisplay, fontSize = 20.sp, letterSpacing = 4.sp),
    headlineSmall = TextStyle(fontFamily = PawnDisplay, fontSize = 18.sp, letterSpacing = 3.sp),
    titleLarge = TextStyle(fontFamily = PawnDisplay, fontSize = 18.sp, letterSpacing = 3.sp),
    titleMedium = TextStyle(fontFamily = PawnDisplay, fontSize = 15.sp, letterSpacing = 2.sp),
    titleSmall = TextStyle(fontFamily = PawnDisplay, fontSize = 13.sp, letterSpacing = 2.sp),
    bodyLarge = TextStyle(fontFamily = PawnMono, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = PawnMono, fontSize = 13.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontFamily = PawnMono, fontSize = 11.sp, lineHeight = 15.sp),
    labelLarge = TextStyle(fontFamily = PawnDisplay, fontSize = 13.sp, letterSpacing = 2.sp),
    labelMedium = TextStyle(fontFamily = PawnDisplay, fontSize = 11.sp, letterSpacing = 2.sp),
    labelSmall = TextStyle(fontFamily = PawnDisplay, fontSize = 9.sp, letterSpacing = 1.5.sp),
)

@Composable
fun PawnTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pawn.Cyan,
            onPrimary = Pawn.Void,
            secondary = Pawn.Amber,
            tertiary = Pawn.Speak,
            background = Pawn.Void,
            onBackground = Pawn.Text,
            surface = Pawn.Void,
            onSurface = Pawn.Text,
            surfaceVariant = Pawn.Panel,
            onSurfaceVariant = Pawn.Muted,
            outline = Pawn.CyanDim,
            error = Pawn.Fault,
        ),
        typography = PawnType,
        content = content,
    )
}
