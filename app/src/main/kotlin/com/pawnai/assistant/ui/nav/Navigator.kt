package com.pawnai.assistant.ui.nav

import androidx.compose.runtime.mutableStateListOf
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.player.Source

/** The settings pages, in the order the settings list shows them. */
enum class SettingsPage(val title: String) {
    SERVER("Pawn server"),
    PHONE_BRIDGE("Phone bridge"),
    VOICE("Voice"),
    LANGUAGE("Language"),
    BRAIN("Brain"),
    AUDIO("Audio & session"),
    PLAYBACK("Playback"),
    RECORDING("Recording"),
    AMBIENT("Ambient recording"),
    SENSORS("Sensors & places"),
    HANDS_FREE("Hands-free & assistant"),
    DIAGNOSTICS("Diagnostics"),
}

/** Everywhere the app can be. [key] names the place for saved scroll positions. */
sealed interface Dest {
    val title: String
    val key: String get() = toString()

    /** The pager: Player | Console | Pawn. */
    data object Home : Dest { override val title = "Console" }
    data class Timer(val id: String) : Dest { override val title get() = "Timer" }
    data class Transcript(val session: String) : Dest { override val title get() = "Transcript" }
    data object Takes : Dest { override val title = "Recordings" }
    data object Reminders : Dest { override val title = "Reminders" }
    data object Places : Dest { override val title = "Places" }
    /** A list of the library: an album, a playlist, a show… */
    data class Music(val source: Source) : Dest {
        override val title get() = source.kind
        override val key get() = "music:" + source.key
    }
    data object Search : Dest { override val title = "Search" }
    data object History : Dest { override val title = "Played here" }
    data object Settings : Dest { override val title = "Settings" }
    data class Setting(val page: SettingsPage) : Dest { override val title get() = page.title }
}

/** A plain back stack that never loses its first entry, [Dest.Home]. */
class Navigator {
    private val stack = mutableStateListOf<Dest>(Dest.Home)

    val current: Dest get() = stack.last()
    val depth: Int get() = stack.size
    val canGoBack: Boolean get() = stack.size > 1

    /** Go to [dest]; one that is already open comes back to the front instead of stacking up. */
    fun open(dest: Dest) {
        val at = stack.indexOfFirst { it.key == dest.key }
        if (at >= 0) while (stack.size > at + 1) stack.removeAt(stack.lastIndex) else stack.add(dest)
    }

    fun back() { if (canGoBack) stack.removeAt(stack.lastIndex) }

    fun home() = open(Dest.Home)
}
