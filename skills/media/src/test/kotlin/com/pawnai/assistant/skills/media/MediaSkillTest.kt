package com.pawnai.assistant.skills.media

import com.pawnai.assistant.sdk.ConversationHandOff
import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.sdk.PlaybackControl
import com.pawnai.assistant.sdk.PlaybackSource
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.Track
import com.pawnai.assistant.skills.pawn.PawnSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import com.pawnai.assistant.testkit.FakePlayback
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.io.IOException

class MediaSkillTest {
    private val player = FakePlayback()
    private var reply = MediaResolved("", emptyList(), false)
    private var linked = true
    private var down = false
    private val targets = mutableListOf<Map<String, Any>>()
    private val library = object : MediaLibrary {
        override fun linked() = linked
        override suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved {
            if (down) throw IOException("unreachable")
            targets += target
            return reply
        }
    }
    private val asked = mutableListOf<String>()
    private val handOff = ConversationHandOff { u, _ -> asked += u; SkillResult(Speech.Text("Ho trovato due articoli."), floor = Floor.Hold(8000)) }
    private val skill = MediaSkill(player)
    private val ctx = FakeSkillContext(
        services = Services.of(PlaybackControl::class to player, MediaLibrary::class to library, ConversationHandOff::class to handOff),
    )

    private fun call(intent: String, slots: Map<String, Any> = emptyMap(), utterance: String = "") =
        Invocation("media", intent, slots, Lang.IT, utterance, Invocation.Source.FAST_PATH)

    private fun said(r: SkillResult) = (r.speech as? Speech.Text)?.text

    private val so = Track("a1", "So What", "https://s/v1/media/a1", "audio", "Kind of Blue", "Miles Davis", 562.0)
    private val freddie = Track("b2", "Freddie Freeloader", "https://s/v1/media/b2", "audio", "Kind of Blue", "Miles Davis", 589.0)

    @Test fun fixtures() = Fixtures.assertFastPath(
        listOf(skill, TimerSkill(), PawnSkill()), Fixtures.resource("fixtures/media.fixtures"),
    )

    @Test fun playsTheResolvedQueueAndSaysWhatTheServerSaid() = runTest {
        reply = MediaResolved("Riproduco Kind of Blue.", listOf(so, freddie), false)
        val r = skill.handle(call("media.play", mapOf("what" to "collection", "name" to "kind of blue")), ctx)
        assertThat(targets.single()).isEqualTo(mapOf("collection" to "kind of blue"))
        assertThat(player.queue).containsExactly(so, freddie)
        assertThat(said(r)).isEqualTo("Riproduco Kind of Blue.")
        assertThat(skill.active()).isTrue()
    }

    @Test fun nothingFoundGoesToTheConversationWithoutTakingTheFloor() = runTest {
        val r = skill.handle(call("media.play", mapOf("what" to "query", "name" to "zebre"), "metti l'articolo sulle zebre"), ctx)
        assertThat(asked).containsExactly("metti l'articolo sulle zebre")
        assertThat(said(r)).isEqualTo("Ho trovato due articoli.")
        assertThat(r.floor).isEqualTo(Floor.Keep)
    }

    @Test fun pendingNarrationOnlySpeaks() = runTest {
        reply = MediaResolved("La narrazione è in preparazione.", emptyList(), true)
        assertThat(said(skill.handle(call("media.play", mapOf("what" to "latest")), ctx))).isEqualTo("La narrazione è in preparazione.")
        assertThat(asked).isEmpty()
        assertThat(player.state.value.playing).isFalse()
    }

    @Test fun unlinkedAndUnreachable() = runTest {
        linked = false
        assertThat(said(skill.handle(call("media.play"), ctx))).isEqualTo("Questo assistente non è collegato a Pawn.")
        linked = true; down = true
        assertThat(said(skill.handle(call("media.play"), ctx))).isEqualTo("Non riesco a raggiungere Pawn.")
    }

    @Test fun controls() = runTest {
        assertThat(said(skill.handle(call("media.pause"), ctx))).isEqualTo("Non c'è niente in riproduzione.")
        player.playQueue(listOf(so, freddie))
        assertThat(said(skill.handle(call("media.now"), ctx))).isEqualTo("So What, di Miles Davis.")
        assertThat(skill.handle(call("media.next"), ctx)).isEqualTo(SkillResult.Silent)
        assertThat(said(skill.handle(call("media.next"), ctx))).isEqualTo("Era l'ultimo.")
        player.playQueue(listOf(so))
        skill.handle(call("media.seek", mapOf("seconds" to -60)), ctx)
        assertThat(player.seeks).containsExactly(-60)
        assertThat(said(skill.handle(call("media.pause"), ctx))).isEqualTo("In pausa.")
        assertThat(player.state.value.paused).isTrue()
        assertThat(said(skill.cancel(ctx)!!)).isEqualTo("Riproduzione fermata.")
        assertThat(player.state.value.source).isEqualTo(PlaybackSource.NONE)
        assertThat(skill.cancel(ctx)).isNull()
    }

    @Test fun nowAlsoAnswersForTheRadio() = runTest {
        player.playRadio("s1", "Radio Deejay", listOf("https://x"))
        player.nowPlaying("Vasco — Albachiara")
        assertThat(said(skill.handle(call("media.now"), ctx))).isEqualTo("Su Radio Deejay: Vasco — Albachiara.")
        assertThat(skill.cancel(ctx)).isNull() // the radio's own "stop"
    }

    @Test fun bastaAscoltareIsOursOnlyWhilePlaying() = runTest {
        assertThat(skill.fastMatch("basta ascoltare", Lang.IT)).isNull()
        player.playQueue(listOf(so))
        assertThat(skill.fastMatch("basta ascoltare", Lang.IT)?.intentId).isEqualTo("media.stop")
    }

    @Test fun targets() {
        assertThat(MediaRules.target(mapOf("what" to "latest", "kind" to "audio"))).isEqualTo(mapOf("latest" to true, "kind" to "audio"))
        assertThat(MediaRules.target(mapOf("what" to "music"))).isEqualTo(mapOf("shelf" to "music"))
        assertThat(MediaRules.target(mapOf("name" to "pqc"))).isEqualTo(mapOf("query" to "pqc"))
        assertThat(MediaRules.target(emptyMap())).isEmpty()
    }

    /** pawnai contracts/voice/media_resolve.json: the server's golden reply. */
    @Test fun resolveContract() {
        val o = Json.parseToJsonElement(Fixtures.text("contracts/voice/media_resolve.json")).jsonObject
        val r = MediaWire.resolved(o) { MediaWire.join("https://pawn.lan:8000/", it) }
        assertThat(r.queue.map { it.title }).containsExactly("So What", "Freddie Freeloader")
        assertThat(r.queue[0].url).isEqualTo("https://pawn.lan:8000/v1/media/a1b2c3d4e5f6?exp=1796000000&sig=0f3c")
        assertThat(r.queue[0].seconds).isEqualTo(562.0)
        assertThat(r.queue[0].artist).isEqualTo("Miles Davis")
        assertThat(r.pending).isTrue()
        assertThat(r.say).startsWith("Riproduco Kind of Blue")
    }

    /** pawnai contracts/voice/media_stream.sse: `media_play` / `media_control` commands as pushed. */
    @Test fun streamContract() {
        val cmds = Fixtures.text("contracts/voice/media_stream.sse").lines()
            .filter { it.startsWith("data: ") && "commands" in it }
            .flatMap { Json.parseToJsonElement(it.removePrefix("data: ")).jsonObject["commands"]!!.jsonArray }
            .map { it.jsonObject }
        assertThat(cmds.map { it["tool"]!!.jsonPrimitive.content }).containsExactly("media_play", "media_play", "media_control", "media_control")
        val append = cmds[1]["args"]!!.jsonObject
        val q = MediaWire.queue(append["queue"]) { MediaWire.join("https://s", it) }
        assertThat(q.single().startS).isEqualTo(61.5)
        assertThat(append["mode"]!!.jsonPrimitive.content).isEqualTo("append")
        assertThat(MediaWire.seek(cmds[3]["args"]!!.jsonObject["seconds"]!!.jsonPrimitive.content)).isEqualTo(30.0 to true)
        assertThat(MediaWire.seek("90")).isEqualTo(90.0 to false)
        assertThat(MediaWire.seek("-15")).isEqualTo(-15.0 to true)
        assertThat(MediaWire.seek("soon")).isNull()
    }
}
