package com.pawnai.reader.ui.paper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Line icons on a 24 by 24 grid, square caps, as in the HUD. */
enum class Icon(val path: String, val solid: Boolean = false) {
    Back("M15,5 L8,12 L15,19"),
    Next("M9,5 L16,12 L9,19"),
    Close("M6,6 L18,18 M18,6 L6,18"),
    Search("M4,10 L4,7 L7,4 L12,4 L15,7 L15,12 L12,15 L7,15 L4,12 Z M14,14 L20,20"),
    Sync("M4,10 V6 L7,4 H17 L20,7 M17,10 L20,7 L17,4 M20,14 V18 L17,20 H7 L4,17 M7,14 L4,17 L7,20"),
    Settings("M4,7 H13 M17,7 H20 M13,5 V9 H17 V5 Z M4,17 H7 M11,17 H20 M7,15 V19 H11 V15 Z"),
    Lock("M5,11 H19 V18 L17,20 H5 Z M8,11 V7 L10,4 H14 L16,7 V11 M12,14 V17"),
    Pen("M4,20 L5,15 L16,4 L20,8 L9,19 Z M13,7 L17,11"),
    Eraser("M4,15 L13,5 L20,11 L12,20 H8 Z M9,10 L16,16"),
    Undo("M8,5 L4,9 L8,13 M4,9 H15 L20,13 V16 L17,19 H9"),
    Contents("M4,6 H6 M9,6 H20 M4,12 H6 M9,12 H20 M4,18 H6 M9,18 H16"),
    Speaker("M4,9 H8 L13,4 V20 L8,15 H4 Z M16,9 V15 M19,6 V18"),
    Play("M7,4 L19,12 L7,20 Z", solid = true),
    Pause("M6,4 H10 V20 H6 Z M14,4 H18 V20 H14 Z", solid = true),
    Letters("M3,19 L8,5 L13,19 M5,14 H11 M15,19 L18,11 L21,19 M16,17 H20"),
    Down("M12,4 V15 M7,11 L12,16 L17,11 M4,20 H20"),
    Here("M4,5 H20 V19 H8 L4,15 Z M8,12 L11,15 L16,9"),
    Marks("M4,4 H20 M4,9 H20 M4,9 V9 M4,14 H12 M16,13 V20 L18,18 L20,20 V13 Z"),
    Check("M4,12 L10,18 L20,6"),
    Trash("M4,7 H20 M9,7 V4 H15 V7 M6,7 L7,20 H17 L18,7 M10,11 V16 M14,11 V16"),
    Slip("M4,4 H20 V14 L14,20 H4 Z M14,20 V14 H20"),
    Minus("M5,12 H19"),
    Plus("M5,12 H19 M12,5 V19"),
    Taller("M5,4 H19 M12,8 V20 M7,15 L12,20 L17,15"),
    Eye("M2,12 L7,7 H17 L22,12 L17,17 H7 Z M10,10 H14 V14 H10 Z"),
    EyeOff("M2,12 L7,7 H17 L22,12 L17,17 H7 Z M5,20 L19,4"),
    Finger("M5,15 V9 L9,4 H15 L19,9 V15 M8,18 V11 L10,8 H14 L16,11 V18 M12,12 V20"),
    Join("M6,4 V9 L12,14 M18,4 V9 L12,14 V20 M9,17 L12,20 L15,17"),
    Home("M4,11 L12,4 L20,11 M6,10 V20 H18 V10 M10,20 V14 H14 V20"),
    /** What is from Pawn, from this device, and from here with its marks there. */
    Pawn("M9,8 L10,4 H14 L15,8 L13,10 L14,16 M9,8 L11,10 L10,16 M8,16 H16 L18,20 H6 Z"),
    Tablet("M5,3 H19 V21 H5 Z M8,6 H16 V15 H8 Z M11,18 H13"),
    Linked("M3,14 H8 V19 H3 Z M16,5 H21 V10 H16 Z M8,16 H12 V8 H16"),
    KeptOut("M5,11 H19 V18 L17,20 H5 Z M8,11 V7 L10,4 H14 L16,7 V11 M9,14 L15,17"),
    Chat("M4,4 H20 V15 H12 L7,20 V15 H4 Z M8,8 H16 M8,11 H13"),
    /** A page as it was printed. */
    Sheet("M6,3 H18 V21 H6 Z M9,7 H15 M9,10 H15 M9,13 H11 M13,13 H15 M9,17 H15"),
    /** Less around the page, and all of it again. */
    Reduce("M4,9 H9 V4 M15,4 V9 H20 M20,15 H15 V20 M9,20 V15 H4"),
    Full("M4,9 V4 H9 M15,4 H20 V9 M20,15 V20 H15 M9,20 H4 V15"),
    /** The way through a document. */
    Ruler("M3,8 H21 V16 H3 Z M7,8 V12 M11,8 V13 M15,8 V12 M18,8 V11"),
    Folder("M3,6 H9 L11,8 H21 V19 H3 Z"),
    Board("M4,4 H11 V11 H4 Z M14,13 H20 V20 H14 Z M11,8 H17 V13"),
}

@Composable
fun PaperIcon(icon: Icon, modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Paper.Ink) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            if (icon.solid) drawPath(path, color) else drawPath(path, color, style = Stroke(1.9f, cap = StrokeCap.Square, join = StrokeJoin.Miter))
        }
    }
}
