package com.pawnai.assistant.ui.hud

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's icons: one angular set on a 24×24 grid, square caps and cut corners, tinted where they are used.
 * `stroke` is drawn as a 1.7 line, `fill` is filled.
 */
object HudIcons {
    private fun icon(name: String, stroke: String = "", fill: String = ""): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (fill.isNotEmpty()) addPath(PathParser().parsePathString(fill).toNodes(), fill = SolidColor(Color.White))
            if (stroke.isNotEmpty()) addPath(
                PathParser().parsePathString(stroke).toNodes(), stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Square, strokeLineJoin = StrokeJoin.Miter,
            )
        }.build()
    }

    // Transport
    val Play by icon("play", fill = "M7 4L20 12L7 20Z")
    val Pause by icon("pause", fill = "M6 4H10V20H6ZM14 4H18V20H14Z")
    val Next by icon("next", fill = "M5 5L15 12L5 19ZM17 5H19.5V19H17Z")
    val Prev by icon("prev", fill = "M19 5L9 12L19 19ZM4.5 5H7V19H4.5Z")
    val Stop by icon("stop", fill = "M6 6H16L18 8V18H8L6 16Z")
    val Forward by icon("forward", "M5 6L11 12L5 18M12 6L18 12L12 18")
    val Rewind by icon("rewind", "M19 6L13 12L19 18M12 6L6 12L12 18")
    val Shuffle by icon("shuffle", "M3 7H7L16 17H20M3 17H7L9.6 14.2M13.4 9.8L16 7H20M18 4.5L20.5 7L18 9.5M18 14.5L20.5 17L18 19.5")
    val Repeat by icon("repeat", "M4 11V7L6 5H19M16.5 2.5L19 5L16.5 7.5M20 13V17L18 19H5M7.5 16.5L5 19L7.5 21.5")
    val RepeatOne by icon("repeat-one", "M4 11V7L6 5H19M16.5 2.5L19 5L16.5 7.5M20 13V17L18 19H5M7.5 16.5L5 19L7.5 21.5M10.8 10.2L12.4 9.2V15")
    val Heart by icon("heart", "M12 20L4 12V7L7 4.5H9.5L12 7L14.5 4.5H17L20 7V12Z")
    val HeartFull by icon("heart-full", "M12 20L4 12V7L7 4.5H9.5L12 7L14.5 4.5H17L20 7V12Z", "M12 20L4 12V7L7 4.5H9.5L12 7L14.5 4.5H17L20 7V12Z")
    val Queue by icon("queue", "M4 6H20M4 11H13M4 16H13", "M16 12L21 15.5L16 19Z")
    val Moon by icon("moon", "M10 4L6 7V15L11 20H17L20 17L14 15L10 10Z")
    val Equaliser by icon("equaliser", "M6 4V9M6 13V20M12 4V13M12 17V20M18 4V6M18 10V20M3.5 11H8.5M9.5 15H14.5M15.5 8H20.5")
    val Speed by icon("speed", "M4 18L3 14L5 8L10 5H14L19 8L21 14L20 18M12 15L16 9.5")
    val Chapters by icon("chapters", "M8 6H20M8 12H20M8 18H20M4 6H4.2M4 12H4.2M4 18H4.2")

    // Library
    val Home by icon("home", "M4 11L12 4L20 11V20H14V14H10V20H4Z")
    val Library by icon("library", "M5 4V20M10 4V20M14 5L20 19")
    val Search by icon("search", "M10 4H12L17 8V12L12 17H9L4 12V8L8 4ZM15.5 15.5L20.5 20.5")
    val Album by icon("album", "M8 3H16L21 8V16L16 21H8L3 16V8ZM11 10H13L14 11V13L13 14H11L10 13V11Z")
    val Artist by icon("artist", "M10 4H14L16 6V10L14 12H10L8 10V6ZM4 20V17L7 15H17L20 17V20")
    val Playlist by icon("playlist", "M4 6H16M4 11H16M4 16H10M17 21V13L21 14M17 19H14.5V21.5H17Z")
    val Podcast by icon("podcast", "M10 9H14V14H10ZM12 14V21M6 15L4 11V8L8 4H16L20 8V11L18 15")
    val Article by icon("article", "M5 4H16L19 7V20H5ZM8 9H16M8 13H16M8 17H13")
    val Radio by icon("radio", "M4 9H20V20H4ZM7 9L17 4M15 13H17V16H15ZM7 13H12M7 16H12")
    val Music by icon("music", "M9 17V5L19 3V15M9 17V20H5V17ZM19 15V18H15V15Z")
    val Download by icon("download", "M12 4V14M8 10.5L12 14.5L16 10.5M4 16V20H20V16")
    val Downloaded by icon("downloaded", "M4 16V20H20V16M6 9L10.5 13.5L18.5 5")
    val Devices by icon("devices", "M3 5H16V9M3 5V15H11M7 19H11M14 11H21V20H14ZM17 17.5H18")
    val Grid by icon("grid", "M4 4H10V10H4ZM14 4H20V10H14ZM4 14H10V20H4ZM14 14H20V20H14Z")
    val Rows by icon("rows", "M4 6H20M4 12H20M4 18H20")
    val Sort by icon("sort", "M7 5V19M4 16L7 19L10 16M13 6H20M13 11H18M13 16H16")
    val Offline by icon("offline", "M4 4L20 20M8 8L4 11M20 11L15 7.4L12 7M8 15L11 13M16 15L14.5 14M12 19H12.2")

    // Navigation and editing
    val Back by icon("back", "M15 5L8 12L15 19")
    val Chevron by icon("chevron", "M9 5L16 12L9 19")
    val Up by icon("up", "M5 15L12 8L19 15")
    val Down by icon("down", "M5 9L12 16L19 9")
    val Close by icon("close", "M6 6L18 18M18 6L6 18")
    val More by icon("more", fill = "M10.5 4H13.5V7H10.5ZM10.5 10.5H13.5V13.5H10.5ZM10.5 17H13.5V20H10.5Z")
    val Plus by icon("plus", "M12 5V19M5 12H19")
    val Check by icon("check", "M5 12.5L10 17.5L19 7")
    val Trash by icon("trash", "M4 7H20M9 7V4H15V7M6 7L7 20H17L18 7M10 11V16M14 11V16")
    val Edit by icon("edit", "M5 19V15L15 5L19 9L9 19ZM12.5 7.5L16.5 11.5")
    val Drag by icon("drag", "M5 9H19M5 15H19")
    val Copy by icon("copy", "M8 8H17L20 11V20H8ZM16 8V4H4V16H8")
    val Quote by icon("quote", "M5 7H10V12L7 17M14 7H19V12L16 17")
    val Pin by icon("pin", "M8 4H16M9 4V10L6 13H18L15 10V4M12 13V20")
    val Send by icon("send", fill = "M4 4L21 12L4 20L7 12Z")
    val Slash by icon("slash", "M15 4L9 20")
    val Undo by icon("undo", "M8 5L4 9L8 13M4 9H16L20 13V16L17 19H9")
    val Refresh by icon("refresh", "M19 9L16 5H9L5 9V14M5 15L8 19H15L19 15V10M19 5V9H15M5 19V15H9")

    // Voice, phone and state
    val Settings by icon("settings", "M10 3H14L15 6L18 5L20 8L18 11V13L20 16L18 19L15 18L14 21H10L9 18L6 19L4 16L6 13V11L4 8L6 5L9 6ZM10.5 10H13.5L14.5 12L13.5 14H10.5L9.5 12Z")
    val Mic by icon("mic", "M9 4L10 3H14L15 4V12L14 13H10L9 12ZM5 11V14L8 17H16L19 14V11M12 17V21M8 21H16")
    val Speaker by icon("speaker", "M4 9H8L13 5V19L8 15H4ZM16.5 9L18 12L16.5 15M19 6L21.5 12L19 18")
    val Mute by icon("mute", "M4 9H8L13 5V19L8 15H4ZM17 9.5L21.5 14.5M21.5 9.5L17 14.5")
    val Headphones by icon("headphones", "M4 14V10L8 5H16L20 10V14M4 13H7V20H4ZM17 13H20V20H17Z")
    val Phone by icon("phone", "M7 3H17V21H7ZM11 18H13")
    val Auto by icon("auto", "M19 8L15 4H9L4 9V14L9 20H15L19 16M19 4V8H15M9.5 15L12 9L14.5 15M10.5 13H13.5")
    val Record by icon("record", fill = "M9 5H15L19 9V15L15 19H9L5 15V9Z")
    val Bookmark by icon("bookmark", "M7 4H17V20L12 16L7 20Z")
    val Place by icon("place", "M9 3H15L19 7V12L12 21L5 12V7ZM10.5 8H13.5V11H10.5Z")
    val Parking by icon("parking", "M5 3H19L21 5V19L19 21H5L3 19V5ZM9 17V7H13L15 9V11L13 13H9")
    val Timer by icon("timer", "M9 2.5H15M9 6H15L19 10V17L15 21H9L5 17V10ZM12 10V14L14.5 15.5")
    val Bell by icon("bell", "M6 17V10L9 5H15L18 10V17L20 18H4ZM10 21H14")
    val Calendar by icon("calendar", "M4 6H20V20H4ZM4 10H20M8 3V7M16 3V7M8 14H12")
    val People by icon("people", "M7 5H11L12 6V9L11 10H7L6 9V6ZM3 19V16L5 14H13L15 16V19M15 5H17L18 6V9L17 10H15.5M17 14H19L21 16V19")
    val Insight by icon("insight", "M9 17V15L6 12V7L9 4H15L18 7V12L15 15V17ZM10 20.5H14")
    val Warning by icon("warning", "M12 4L21 20H3ZM12 10V14.5M12 17H12.1")
    val Lock by icon("lock", "M5 11H17L19 13V21H7L5 19ZM8 11V7L10 4H14L16 7V11M12 15V17.5")
    val Unlock by icon("unlock", "M5 11H17L19 13V21H7L5 19ZM8 11V7L10 4H14L16 6M12 15V17.5")
    val Wave by icon("wave", "M4 10V14M8 7V17M12 4V20M16 8V16M20 10V14")
    val Link by icon("link", "M10 14L14 10M8 11L5 14V17L7 19H10L13 16M16 13L19 10V7L17 5H14L11 8")
}

/** An icon with a spoken [label], or null when the text beside it already says it. */
@Composable
fun HudIcon(icon: ImageVector, label: String?, modifier: Modifier = Modifier, tint: Color = Pawn.Cyan, size: Dp = 20.dp) =
    Image(icon, label, modifier.size(size), colorFilter = ColorFilter.tint(tint))
