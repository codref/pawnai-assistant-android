package com.pawnai.assistant.ui.player

import androidx.compose.ui.graphics.vector.ImageVector
import com.pawnai.assistant.sdk.LibraryGroup
import com.pawnai.assistant.sdk.Playlist
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.ui.hud.HudIcons

/** A list of the library that has a page of its own. */
sealed interface Source {
    val title: String
    val sub: String get() = ""
    val coverUrl: String get() = ""
    /** Names the page (saved scroll) and tells whether it is the one playing. */
    val key: String
    /** The word above the title: `ALBUM`. */
    val kind: String
    val icon: ImageVector
    val seed: String get() = "$title|$sub"

    /** Does [t] belong here? How a page fills itself from the downloads when there is no connection. */
    fun has(t: Track): Boolean = false

    data class List(val id: String, override val title: String, override val coverUrl: String = "", val liked: Boolean = false) : Source {
        override val key get() = "playlist:$id"
        override val kind get() = "playlist"
        override val icon get() = if (liked) HudIcons.HeartFull else HudIcons.Playlist
    }

    data class Album(override val title: String, val artist: String, override val coverUrl: String = "") : Source {
        /** As the server names an album: two artists can each have one called the same. */
        val id get() = "${title.lowercase()}|${artist.lowercase()}"
        override val sub get() = artist
        override val key get() = "album:$id"
        override val kind get() = "album"
        override val icon get() = HudIcons.Album
        override fun has(t: Track) = t.album.equals(title, true) && t.artist.equals(artist, true)
    }

    data class Artist(override val title: String, override val coverUrl: String = "") : Source {
        override val key get() = "artist:${title.lowercase()}"
        override val kind get() = "artist"
        override val icon get() = HudIcons.Artist
        override fun has(t: Track) = t.kind == "audio" && t.podcast.isEmpty() && t.artist.equals(title, true)
    }

    data class Show(override val title: String, override val coverUrl: String = "") : Source {
        override val key get() = "show:${title.lowercase()}"
        override val kind get() = "podcast"
        override val icon get() = HudIcons.Podcast
        override fun has(t: Track) = t.podcast.equals(title, true)
    }

    data class Folder(override val title: String, override val coverUrl: String = "") : Source {
        override val key get() = "folder:$title"
        override val kind get() = "collection"
        override val icon get() = HudIcons.Library
        override fun has(t: Track) = t.collection == title
    }

    /** Everything of one kind: `music`, `podcasts`, `listen` (articles). */
    data class Shelf(val id: String) : Source {
        override val title get() = when (id) { "music" -> "All songs"; "podcasts" -> "All episodes"; else -> "Articles" }
        override val key get() = "shelf:$id"
        override val kind get() = "library"
        override val icon get() = when (id) { "music" -> HudIcons.Music; "podcasts" -> HudIcons.Podcast; else -> HudIcons.Article }
        override fun has(t: Track) = when (id) {
            "music" -> t.kind == "audio" && t.podcast.isEmpty()
            "podcasts" -> t.podcast.isNotEmpty()
            else -> t.kind != "audio"
        }
    }

    data object Downloaded : Source {
        override val title get() = "On this phone"
        override val key get() = "downloads"
        override val kind get() = "downloads"
        override val icon get() = HudIcons.Downloaded
        override fun has(t: Track) = true
    }

    companion object {
        fun of(p: Playlist) = List(p.id, p.name, p.coverUrl, p.liked)
        fun of(by: String, g: LibraryGroup): Source = when (by) {
            "album" -> Album(g.name, g.sub, g.coverUrl)
            "artist" -> Artist(g.name, g.coverUrl)
            else -> Show(g.name, g.coverUrl)
        }
    }
}
