package com.pawnai.assistant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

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
        content = content,
    )
}
