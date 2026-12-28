package com.pawnai.assistant.ui

import com.pawnai.assistant.playback.Deck
import com.pawnai.assistant.playback.RadioNow
import com.pawnai.assistant.player.QueueEntry
import com.pawnai.assistant.player.QueueState
import com.pawnai.assistant.sdk.LibraryEntry
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.ui.nav.Dest
import com.pawnai.assistant.ui.nav.Navigator
import com.pawnai.assistant.ui.player.Source
import com.pawnai.assistant.ui.player.Tint
import com.pawnai.assistant.ui.player.credits
import com.pawnai.assistant.ui.player.hudLength
import com.pawnai.assistant.ui.player.length
import com.pawnai.assistant.ui.player.speedText
import com.pawnai.assistant.widget.WidgetFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPartsTest {
    private val song = Track("a", "So What", "", "audio", "Jazz", "Miles Davis", 562.0, album = "Kind of Blue")
    private val episode = Track("p", "Red shift", "", "audio", podcast = "Deep Dives", seconds = 3600.0)
    private val article = Track("n", "On sleep", "", seconds = 45.0)

    @Test fun `a page knows its tracks`() {
        assertTrue(Source.Album("Kind of Blue", "Miles Davis").has(song))
        assertFalse(Source.Album("Kind of Blue", "Somebody else").has(song))
        assertEquals("kind of blue|miles davis", Source.Album("Kind of Blue", "Miles Davis").id)
        assertTrue(Source.Show("deep dives").has(episode))
        assertFalse(Source.Artist("Miles Davis").has(episode))
        assertEquals(listOf(true, false, false), listOf(song, episode, article).map { Source.Shelf("music").has(it) })
        assertEquals(listOf(false, false, true), listOf(song, episode, article).map { Source.Shelf("listen").has(it) })
    }

    @Test fun `what a row says`() {
        assertEquals("Miles Davis · Kind of Blue", song.credits())
        assertEquals("Deep Dives", episode.credits())
        assertEquals("article", article.credits())
        assertEquals("9 min", LibraryEntry(song, true, 60.0).length())
        assertEquals("45 min left", LibraryEntry(episode, true, 900.0).length())
        assertEquals("not read aloud yet", LibraryEntry(article.copy(seconds = null), false).length())
        assertEquals(listOf("45 s", "1 h", "1 h 30"), listOf(45.0, 3600.0, 5400.0).map(::hudLength))
        assertEquals(listOf("1", "1.5", "1.75"), listOf(1f, 1.5f, 1.75f).map(::speedText))
    }

    @Test fun `the cover's colour is its strongest, not its largest`() {
        val grey = 0xFF202020.toInt()
        val pink = 0xFFE0207A.toInt()
        val c = Tint.of(IntArray(100) { if (it < 80) grey else pink })!!
        assertTrue(c.red > 0.9f && c.green < 0.5f)
        assertNull(Tint.of(IntArray(100) { grey }))
    }

    @Test fun `the same list opened again comes back to the front`() {
        val nav = Navigator()
        nav.open(Dest.Music(Source.Album("X", "Y")))
        nav.open(Dest.Search)
        nav.open(Dest.Music(Source.Album("x", "y", coverUrl = "https://new-link")))
        assertEquals(2, nav.depth)
    }

    @Test fun `the widget's face`() {
        val abs = { u: String -> "https://s$u" }
        assertEquals("nothing playing", WidgetFace.of(Deck(), abs).sub)
        val radio = WidgetFace.of(Deck(radio = RadioNow("s1", "Deejay", nowPlaying = "A - B"), playing = true), abs)
        assertEquals(listOf("Deejay", "A - B", true, false), listOf(radio.title, radio.sub, radio.playing, radio.skips))
        val e = QueueEntry("k", "a", "04 - So-What", "Miles Davis", coverUrl = "/c")
        val here = Deck(queue = QueueState(entries = listOf(e), currentKey = "k"), positionS = 3.0)
        val face = WidgetFace.of(here, abs)
        assertEquals(listOf("So What", "Miles Davis", "https://s/c"), listOf(face.title, face.sub, face.coverUrl))
        assertEquals("a second gone by draws nothing", face, WidgetFace.of(here.copy(positionS = 4.0), abs))
        assertEquals("on Chrome", WidgetFace.of(here.copy(remote = "Chrome"), abs).sub)
    }
}
