package com.pawnai.assistant.ui

import com.pawnai.assistant.ui.hud.CoverArt
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same record must get the same cover here and in the portal: values from portal/src/lib/coverArt.ts. */
class CoverArtTest {
    private fun check(seed: String, hash: Long, a: Int, b: Int, sunY: Int, sunR: Int, bars: List<Int>, glyph: String) {
        assertEquals(hash, CoverArt.hash(seed.lowercase()))
        assertEquals(CoverArt(CoverArt.INKS[a], CoverArt.INKS[b], sunY, sunR, bars, glyph), CoverArt.of(seed))
    }

    @Test fun `the letter is a letter when there is one`() {
        assertEquals("R", CoverArt.of("04 - Red|Nobody").glyph)
        assertEquals("1", CoverArt.of("1984|Orwell").glyph)
    }

    @Test fun `matches the portal`() {
        check("Discovery Daft Punk", 542742398, 6, 1, 40, 21, listOf(21, 12, 10, 9, 14, 20, 5, 25, 14), "D")
        check("Città vuota Mina", 92364133, 5, 7, 49, 24, listOf(20, 4, 4, 19, 7, 10, 6, 22, 15), "C")
        check("x", 4245442695, 7, 2, 40, 14, listOf(11, 11, 10, 20, 21, 14, 14, 18, 25), "X")
    }
}
