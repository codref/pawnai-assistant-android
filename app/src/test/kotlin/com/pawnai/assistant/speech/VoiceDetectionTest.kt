package com.pawnai.assistant.speech

import com.pawnai.assistant.speech.vad.Endpointer
import com.pawnai.assistant.speech.vad.Endpointer.Event
import com.pawnai.assistant.speech.vad.VoiceLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDetectionTest {
    private fun Endpointer.feed(prob: Float, ms: Int): List<Event> = List(ms / 40) { push(prob) }.filter { it != Event.NONE }

    @Test fun `a soft syllable keeps a turn open but does not start one`() {
        val e = Endpointer()
        assertTrue(e.feed(0.35f, 2000).isEmpty())
        assertEquals(listOf(Event.SPEECH_START), e.feed(0.9f, 400))
        assertTrue(e.feed(0.3f, 3000).isEmpty())
        assertTrue(e.inSpeech)
    }

    @Test fun `a command ends after a short pause, a story after a longer one`() {
        val e = Endpointer()
        e.feed(0.9f, 1000)
        assertEquals(listOf(Event.SPEECH_END), e.feed(0.05f, 920))
        e.reset()
        e.feed(0.9f, 3000)
        assertTrue(e.long)
        assertTrue(e.feed(0.05f, 1400).isEmpty())
        e.feed(0.9f, 400) // the next sentence
        assertEquals(listOf(Event.SPEECH_END), e.feed(0.05f, 1640))
    }

    private fun tone(peak: Float) = ShortArray(640) { if (it % 8 == 0) (peak * 32767).toInt().toShort() else 0 }

    @Test fun `a quiet voice is lifted, a loud one left alone, noise ignored`() {
        val l = VoiceLevel()
        repeat(50) { l.hear(tone(0.01f), speech = false) }
        assertEquals(1f, l.gain, 0f)
        repeat(5) { l.hear(tone(0.05f), speech = true) }
        assertEquals(10f, l.gain, 0.2f)
        repeat(60) { l.hear(tone(0.8f), speech = true) }
        assertEquals(1f, l.gain, 0f)
        repeat(1000) { l.hear(tone(0.005f), speech = true) }
        assertEquals("capped", VoiceLevel.MAX_GAIN, l.gain, 0.01f)
    }

    @Test fun `words the detector missed teach the level, one click does not`() {
        val l = VoiceLevel()
        l.hear(tone(0.9f), speech = false)
        repeat(10) { l.hear(tone(0.05f), speech = false) }
        l.wasSpeech()
        assertEquals(0.05f, l.voice, 0.002f)
        val silent = VoiceLevel()
        repeat(10) { silent.hear(tone(0.001f), speech = false) }
        silent.wasSpeech()
        assertFalse(silent.voice > 0f)
    }
}
