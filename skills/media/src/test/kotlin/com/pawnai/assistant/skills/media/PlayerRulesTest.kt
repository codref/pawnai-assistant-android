package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.RepeatMode
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.Text
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.sdk.name
import com.pawnai.assistant.skills.pawn.PawnSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import com.pawnai.assistant.testkit.FakePlayback
import com.pawnai.assistant.testkit.FakeSkillContext
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class PlayerRulesTest {
    private val player = FakePlayback()
    private val targets = mutableListOf<Map<String, Any>>()
    private val added = mutableListOf<Pair<String, String>>()
    private val episode = Track("p1", "Red shift", "https://s/p1", "audio", podcast = "Deep Dives", seconds = 1800.0)
    private val song = Track("a1", "04 - So-What", "https://s/a1", "audio", artist = "Miles Davis")
    private val library = object : MediaLibrary {
        override fun linked() = true
        override suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved { targets += target; return MediaResolved("Ok.", listOf(song), false) }
        override suspend fun episodes(show: String) = if (show == "deep dives") listOf(episode) else emptyList()
        override suspend fun addTo(playlist: String, itemId: String) = if (playlist == "relax") "Relax".also { added += it to itemId } else null
    }
    private val skill = MediaSkill(player)
    private val ctx = FakeSkillContext(services = Services.of(PlaybackControl::class to player, MediaLibrary::class to library))

    private fun match(said: String, lang: Lang = Lang.IT) = skill.fastMatch(Text.normalize(said), lang)

    private suspend fun say(said: String, lang: Lang = Lang.IT): String? {
        val m = match(said, lang) ?: error("no match: $said")
        val r = skill.handle(Invocation("media", m.intentId, m.slots, lang, said, Invocation.Source.FAST_PATH), ctx)
        return if (r == SkillResult.Silent) null else (r.speech as? Speech.Text)?.text
    }

    @Test fun `each phrase is the right command`() = runTest {
        player.playQueue(listOf(song))
        val cases = """
            it|riproduzione casuale|media.shuffle on=yes
            it|metti in ordine casuale|media.shuffle on=yes
            it|mescola la coda|media.shuffle on=yes
            it|togli la riproduzione casuale|media.shuffle on=no
            en|turn on shuffle|media.shuffle on=yes
            en|shuffle off|media.shuffle on=no
            it|ripeti questa canzone|media.repeat mode=one
            it|ripeti la playlist|media.repeat mode=all
            it|non ripetere più|media.repeat mode=off
            en|repeat this song|media.repeat mode=one
            en|stop repeating|media.repeat mode=off
            it|mi piace|media.like on=yes
            it|mi piace questa canzone|media.like on=yes
            it|aggiungi questo brano ai preferiti|media.like on=yes
            it|togli questa dai preferiti|media.like on=no
            it|non mi piace questa canzone|media.like on=no
            en|i like this song|media.like on=yes
            en|remove this from my favourites|media.like on=no
            it|velocità 1.5|media.speed speed=1.5
            it|velocità uno e mezzo|media.speed speed=1.5
            it|a velocità normale|media.speed speed=1.0
            it|più veloce|media.speed change=faster
            en|slow down|media.speed change=slower
            en|double speed|media.speed speed=2.0
            en|set the speed to 1.25|media.speed speed=1.25
            it|spegni la musica tra venti minuti|media.sleep minutes=20
            it|fermati tra mezz'ora|media.sleep minutes=30
            it|timer di spegnimento di 45 minuti|media.sleep minutes=45
            it|fermati alla fine di questa canzone|media.sleep at=track
            it|fermati alla fine del capitolo|media.sleep at=chapter
            it|togli il timer di spegnimento|media.sleep at=off
            en|sleep timer 20 minutes|media.sleep minutes=20
            en|stop after this episode|media.sleep at=track
            it|riproduci qui|media.here
            it|sposta la musica qui|media.here
            en|play it here|media.here
            it|aggiungi questa canzone alla playlist relax|media.add playlist=relax
            it|aggiungila alla playlist relax|media.add playlist=relax
            en|add this to my gym playlist|media.add playlist=gym
            en|add this song to the playlist gym|media.add playlist=gym
            it|metti la mia musica in ordine casuale|media.play what=music shuffle=yes
            en|shuffle my music|media.play what=music shuffle=yes
            it|metti il podcast deep dives|media.play what=podcast name=deep dives
            it|metti l'ultima puntata di deep dives|media.play what=podcast name=deep dives
            it|metti la collezione jazz|media.play what=collection name=jazz
            it|aggiungi la collezione jazz alla coda|media.queue what=collection name=jazz at=end
        """.trimIndent().lines().map { it.split('|') }
        val wrong = cases.mapNotNull { (lang, said, want) ->
            val m = SkillRegistry(listOf(skill, TimerSkill(), PawnSkill())).matcher.match(said, Lang.of(lang))
            val got = m?.let { (listOf(it.intent.id) + it.slots.map { (k, v) -> "$k=$v" }).joinToString(" ") }
            if (got == want) null else "$said: $got"
        }
        assertThat(wrong).isEmpty()
    }

    @Test fun `vague words are left alone when nothing plays`() {
        for (said in listOf("mi piace", "più veloce", "casuale", "ripeti questa", "fermati tra dieci minuti")) assertThat(match(said)).describedAs(said).isNull()
        assertThat(match("riproduci qui")?.intentId).isEqualTo("media.here")
    }

    @Test fun `ordinary talk is not a command`() = runTest {
        player.playQueue(listOf(song))
        for (said in listOf("mi piace la pizza", "ripeti", "aggiungi il latte alla lista", "a che velocità va la luce", "imposta un timer di 20 minuti", "metti un timer tra venti minuti")) {
            assertThat(match(said)?.intentId).describedAs(said).isNull()
        }
    }

    @Test fun `the player does as it is told`() = runTest {
        player.playQueue(listOf(song))
        assertThat(say("riproduzione casuale")).isEqualTo("Ordine casuale.")
        assertThat(player.state.value.shuffle).isTrue()
        say("ripeti questa canzone")
        assertThat(player.state.value.repeat).isEqualTo(RepeatMode.ONE)
        assertThat(say("mi piace")).isEqualTo("Aggiunto ai preferiti.")
        assertThat(player.likes).containsExactly("a1")
        assertThat(say("spegni la musica tra venti minuti")).isEqualTo("Mi fermo tra 20 minuti.")
        assertThat(player.sleep).isEqualTo(20)
        assertThat(say("aggiungi questa canzone alla playlist relax")).isEqualTo("Aggiunto a Relax.")
        assertThat(added).containsExactly("Relax" to "a1")
        assertThat(say("aggiungi questa canzone alla playlist corsa")).isEqualTo("Non c'è una playlist corsa.")
        assertThat(say("più veloce")).startsWith("La musica va sempre")
        assertThat(say("cosa sta suonando")).isEqualTo("So What, di Miles Davis.")
        assertThat(say("riproduci qui")).isEqualTo("Non c'è niente da portare qui.")
    }

    @Test fun `a podcast by name, at the speed asked for`() = runTest {
        assertThat(say("metti il podcast deep dives")).isEqualTo("Riproduco Deep Dives: Red shift.")
        assertThat(targets).isEmpty()
        assertThat(say("velocità uno e mezzo")).isEqualTo("Velocità 1,5.")
        assertThat(say("più veloce")).isEqualTo("Velocità 1,75.")
        say("metti il podcast sconosciuto")
        assertThat(targets.single()).isEqualTo(mapOf("query" to "sconosciuto"))
        say("metti la mia musica in ordine casuale")
        assertThat(targets.last()).isEqualTo(mapOf("shelf" to "music", "shuffle" to true))
    }

    @Test fun `the radio sleeps too, and says what it cannot do`() = runTest {
        player.playRadio("s1", "Radio Deejay", listOf("https://x"))
        assertThat(say("spegni la radio tra dieci minuti")).isEqualTo("Mi fermo tra 10 minuti.")
        assertThat(say("ripeti questa canzone")).isEqualTo("Con la radio non si può.")
    }

    @Test fun `file names read as titles`() {
        fun tidy(s: String) = Track("x", s, "", "audio").name
        assertThat(tidy("04 - 99-Days-In-The-Rain")).isEqualTo("99 Days In The Rain")
        assertThat(tidy("07 - Paper-moon")).isEqualTo("Paper moon")
        assertThat(tidy("01_intro_theme")).isEqualTo("intro theme")
        for (fine in listOf("So What", "99 Luftballons", "1979", "Anti-Hero (Live)", "24K Magic", "7 rings")) assertThat(tidy(fine)).isEqualTo(fine)
    }

    @Test fun `a name heard badly is still found`() {
        val names = listOf("Relax", "Corsa mattutina", "Deep Dives")
        assertThat(Spoken.closest("relax", names)).isEqualTo(0)
        assertThat(Spoken.closest("corsa", names)).isEqualTo(1)
        assertThat(Spoken.closest("deep dive", names)).isEqualTo(2)
        assertThat(Spoken.closest("palestra", names)).isNull()
    }
}
