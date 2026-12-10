package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.intent
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.core.CoreSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class RouterTest {
    /** A conversational skill, like the pawn-server chat: holds the floor until "fine". */
    private class ChatSkill : Skill {
        val heard = mutableListOf<String>()
        var cancelled = false
        override val manifest = SkillManifest("chat", mapOf(Lang.IT to "Chat"))
        override val intents = listOf(
            intent("chat.start") { description = "Start a conversation"; phrases(Lang.IT, "parliamo") },
            intent("chat.end") { description = "End the conversation"; phrases(Lang.IT, "fine conversazione") },
        )
        override suspend fun handle(call: Invocation, ctx: SkillContext) = when (call.intentId) {
            "chat.start" -> SkillResult(Speech.Text("Dimmi."), floor = Floor.Hold(8000))
            else -> SkillResult(Speech.Text("Ciao."), floor = Floor.Release)
        }
        override suspend fun converse(text: String, ctx: SkillContext): SkillResult {
            heard += text
            return SkillResult(Speech.Text("ok: $text"), floor = Floor.Hold(8000))
        }
        override suspend fun cancel(ctx: SkillContext): SkillResult { cancelled = true; return SkillResult.say("Chiudo.") }
    }

    private val chat = ChatSkill()
    private val skills = listOf(CoreSkill(), ClockSkill(), TimerSkill(), chat)
    private val ctx = FakeSkillContext()

    /** Every shipped skill, as the app registers them. Add new skills here. */
    private fun allSkills(): List<Skill> = listOf(
        CoreSkill(), ClockSkill(), TimerSkill(), com.pawnai.assistant.skills.handsfree.HandsFreeSkill(),
        com.pawnai.assistant.skills.phone.PhoneSkill(), com.pawnai.assistant.skills.pawn.PawnSkill(),
        com.pawnai.assistant.skills.pawn.NoteSkill(), com.pawnai.assistant.skills.language.LanguageSkill(),
        com.pawnai.assistant.skills.media.MediaSkill(), com.pawnai.assistant.skills.radio.RadioSkill(),
        com.pawnai.assistant.skills.recording.RecordingSkill(), com.pawnai.assistant.skills.places.PlacesSkill(),
    )
    private val fixtureFiles = listOf("core", "clock", "timer", "handsfree", "phone", "pawn", "note", "language", "media", "radio", "recording", "places")

    @Test fun allFixturesTogetherHaveNoCrossSkillConflicts() =
        Fixtures.assertFastPath(allSkills(), fixtureFiles.flatMap { Fixtures.resource("fixtures/$it.fixtures") })

    /** pawnai contracts/utterances/shared.fixtures: the Linux assistant must route these the same way. */
    @Test fun sharedUtterancesMatchTheLinuxAssistant() =
        Fixtures.assertFastPath(allSkills(), Fixtures.resource("contracts/utterances/shared.fixtures"))

    /** pawnai contracts/utterances/media.fixtures: library playback and radio, as Linux routes them. */
    @Test fun mediaUtterancesMatchTheLinuxAssistant() =
        Fixtures.assertFastPath(allSkills(), Fixtures.resource("contracts/utterances/media.fixtures"))

    @Test fun aBareStopReachesPlaybackWhenTheLastSkillHasNothingToStop() = runTest {
        val player = com.pawnai.assistant.testkit.FakePlayback()
        val radio = com.pawnai.assistant.skills.radio.RadioSkill(playback = player)
        val r = Router(SkillRegistry(listOf(CoreSkill(), ClockSkill(), radio)))
        player.playRadio("s1", "Radio Deejay", listOf("https://x"))
        r.handle("che ore sono", ctx)
        val t = r.handle("basta", ctx)
        assertThat(t.skillId).isEqualTo("radio")
        assertThat((t.result.speech as Speech.Text).text).isEqualTo("Radio spenta.")
        assertThat(player.state.value.playing).isFalse()
        // Nothing playing: plain "Ok.".
        assertThat(r.handle("basta", ctx).skillId).isEqualTo("core")
    }

    @Test fun fastPathRoutes() = runTest {
        val r = Router(SkillRegistry(skills))
        val t = r.handle("metti un timer di 5 minuti", ctx)
        assertThat(t.route).isEqualTo(Route.FAST_PATH)
        assertThat(t.skillId).isEqualTo("timer")
        assertThat(ctx.timers.started).hasSize(1)
    }

    @Test fun floorCapturesFreeSpeechUntilCancelled() = runTest {
        val r = Router(SkillRegistry(skills))
        r.handle("parliamo", ctx)
        assertThat(r.floorHolder).isEqualTo("chat")

        // Even an utterance that would match another skill goes to the conversation.
        val t = r.handle("che ore sono secondo te", ctx)
        assertThat(t.route).isEqualTo(Route.FLOOR_CONVERSE)
        assertThat(chat.heard).containsExactly("che ore sono secondo te")

        // An exact local command still runs locally, and the conversation keeps the floor.
        val local = r.handle("che ore sono", ctx)
        assertThat(local.route).isEqualTo(Route.FLOOR_LOCAL)
        assertThat(local.skillId).isEqualTo("clock")
        assertThat(r.floorHolder).isEqualTo("chat")

        val stop = r.handle("stop", ctx)
        assertThat(stop.route).isEqualTo(Route.FLOOR_INTENT)
        assertThat(chat.cancelled).isTrue()
        assertThat((stop.result.speech as Speech.Text).text).isEqualTo("Chiudo.")
        assertThat(r.floorHolder).isNull()

        assertThat(r.handle("che ore sono", ctx).skillId).isEqualTo("clock")
    }

    @Test fun quickDropWinsTheFastPathEvenMidConversation() = runTest {
        val r = Router(SkillRegistry(skills + com.pawnai.assistant.skills.pawn.NoteSkill()))
        val t = r.handle("Nota: comprare il latte", ctx)
        assertThat(t.route).isEqualTo(Route.FAST_PATH)
        assertThat(t.invocation?.slots?.get("text")).isEqualTo("comprare il latte")

        r.handle("parliamo", ctx)
        val mid = r.handle("nota, chiama Anna per il preventivo", ctx)
        assertThat(mid.route).isEqualTo(Route.FLOOR_LOCAL)
        assertThat(mid.skillId).isEqualTo("note")
        assertThat(chat.heard).isEmpty() // never a conversation turn
        assertThat(r.floorHolder).isEqualTo("chat") // and the conversation stays open

        // Without the colon or comma it is just talk.
        assertThat(r.handle("note che cosa hai detto", ctx).route).isEqualTo(Route.FLOOR_CONVERSE)
    }

    @Test fun holdOpensConversationWithoutTrigger() = runTest {
        val r = Router(SkillRegistry(skills))
        r.hold("chat", 60_000)
        val t = r.handle("raccontami del tuo weekend", ctx)
        assertThat(t.route).isEqualTo(Route.FLOOR_CONVERSE)
        assertThat(r.floorListenMs).isEqualTo(8000) // the skill's own answer sets it again
    }

    @Test fun floorOwnIntentReleases() = runTest {
        val r = Router(SkillRegistry(skills))
        r.handle("parliamo", ctx)
        val t = r.handle("fine conversazione", ctx)
        assertThat(t.route).isEqualTo(Route.FLOOR_INTENT)
        assertThat(r.floorHolder).isNull()
    }

    @Test fun toolCallFallbackAndUnknown() = runTest {
        val selector = ToolSelector { _, lang, reg ->
            Invocation("clock", "clock.date", emptyMap(), lang, "", Invocation.Source.TOOL_CALL)
                .takeIf { reg.skill("clock") != null }?.let { Selection.Call(it) }
        }
        val local = Router(SkillRegistry(skills), listOf(SelectorBackend("local", selector)))
        val t = local.handle("in che data siamo arrivati", ctx)
        assertThat(t.route).isEqualTo(Route.TOOL_CALL)
        assertThat(t.backend).isEqualTo("local")

        val withFallback = Router(SkillRegistry(skills), listOf(SkillBackend("pawn", "chat")))
        val fb = withFallback.handle("raccontami una barzelletta", ctx)
        assertThat(fb.route).isEqualTo(Route.FALLBACK)
        assertThat(withFallback.floorHolder).isEqualTo("chat")

        val unknown = Router(SkillRegistry(skills)).handle("raccontami una barzelletta", ctx)
        assertThat(unknown.route).isEqualTo(Route.UNKNOWN)
    }

    private val talker = ToolSelector { _, _, _ -> Selection.Reply("Ecco una barzelletta.") }

    @Test fun chainOrderDecidesWhoAnswers() = runTest {
        val localFirst = Router(SkillRegistry(skills), listOf(SelectorBackend("local", talker), SkillBackend("pawn", "chat")))
        val a = localFirst.handle("raccontami una barzelletta", ctx)
        assertThat(a.route).isEqualTo(Route.LLM_REPLY)
        assertThat((a.result.speech as Speech.Text).text).isEqualTo("Ecco una barzelletta.")

        val pawnFirst = Router(SkillRegistry(skills), listOf(SkillBackend("pawn", "chat"), SelectorBackend("local", talker)))
        val b = pawnFirst.handle("raccontami una barzelletta", ctx)
        assertThat(b.route).isEqualTo(Route.FALLBACK)
        assertThat(b.backend).isEqualTo("pawn")
    }

    @Test fun unavailableAndDecliningBackendsAreSkipped() = runTest {
        val down = SkillBackend("pawn", "chat") { "unreachable" }
        val silent = SelectorBackend("mute", { _, _, _ -> null })
        val r = Router(SkillRegistry(skills), listOf(down, silent, SelectorBackend("local", talker)))
        val t = r.handle("raccontami una barzelletta", ctx)
        assertThat(t.backend).isEqualTo("local")
        assertThat(t.skipped).containsExactly("pawn: unreachable", "mute: declined")
        assertThat(chat.heard).isEmpty()
    }

    @Test fun localSkillsWinEvenWithPawnFirst() = runTest {
        val r = Router(SkillRegistry(skills), listOf(SkillBackend("pawn", "chat"), SelectorBackend("local", talker)))
        val t = r.handle("che ore sono", ctx)
        assertThat(t.route).isEqualTo(Route.FAST_PATH)
        assertThat(t.skillId).isEqualTo("clock")
        assertThat(chat.heard).isEmpty()
    }

    /** A conversational backend that can be switched off-line, like pawn-server. */
    private class FlakyChat : Skill {
        var online = true
        override val manifest = SkillManifest("flaky", mapOf(Lang.IT to "Flaky"))
        override val intents = listOf(intent("flaky.start") { description = "Start"; phrases(Lang.IT, "apri flaky") })
        override suspend fun handle(call: Invocation, ctx: SkillContext) = SkillResult(Speech.Text("Dimmi."), floor = Floor.Hold(8000))
        override suspend fun tryConverse(text: String, ctx: SkillContext) =
            if (online) SkillResult(Speech.Text("server: $text"), floor = Floor.Hold(8000)) else null
        override suspend fun converse(text: String, ctx: SkillContext) =
            tryConverse(text, ctx) ?: SkillResult(Speech.Text("non raggiungibile"), floor = Floor.Hold(8000))
    }

    @Test fun floorHolderOfflineFallsToTheRestOfTheChain() = runTest {
        val flaky = FlakyChat()
        val r = Router(SkillRegistry(skills + flaky), listOf(SkillBackend("pawn", "flaky"), SelectorBackend("local", talker)))
        r.handle("apri flaky", ctx)
        assertThat(r.floorHolder).isEqualTo("flaky")
        flaky.online = false
        val t = r.handle("raccontami una barzelletta", ctx)
        assertThat(t.backend).isEqualTo("local")
        assertThat(t.skipped).containsExactly("pawn: unreachable")
        flaky.online = true
        assertThat(r.handle("e poi?", ctx).route).isEqualTo(Route.FLOOR_CONVERSE)
    }

    @Test fun toolCallIntoADisabledRemoteSkillDeclines() = runTest {
        val askChat = ToolSelector { _, lang, _ ->
            Selection.Call(Invocation("chat", "chat.start", emptyMap(), lang, "", Invocation.Source.TOOL_CALL))
        }
        val r = Router(SkillRegistry(skills), listOf(SelectorBackend("local", askChat))).apply { remoteSkills = setOf("chat") }
        assertThat(r.handle("chiedi al server una cosa", ctx).route).isEqualTo(Route.UNKNOWN)
        r.chain = listOf(SelectorBackend("local", askChat), SkillBackend("pawn", "chat"))
        assertThat(r.handle("chiedi al server una cosa", ctx).route).isEqualTo(Route.TOOL_CALL)
    }

    /** The phone's LLM as a tool router: starts a 10-minute timer, and counts its runs. */
    private class TimerPicker : ToolSelector {
        var runs = 0
        override suspend fun select(utterance: String, lang: Lang, registry: SkillRegistry): Selection {
            runs++
            return Selection.Call(Invocation("timer", "timer.set", mapOf("duration" to 600), lang, utterance, Invocation.Source.TOOL_CALL))
        }
    }

    @Test fun fuzzyLocalCommandRunsMidConversation() = runTest {
        val r = Router(SkillRegistry(skills))
        r.handle("parliamo", ctx)
        val t = r.handle("che ore sonno", ctx) // an STT slip of a whole command
        assertThat(t.route).isEqualTo(Route.FLOOR_LOCAL)
        assertThat(t.skillId).isEqualTo("clock")
        assertThat(r.floorHolder).isEqualTo("chat")
        assertThat(chat.heard).isEmpty()
    }

    @Test fun cuedCommandGoesToTheLocalLlmBeforePawn() = runTest {
        val picker = TimerPicker()
        val r = Router(SkillRegistry(skills), listOf(SkillBackend("pawn", "chat"), SelectorBackend("local", picker)))
            .apply { remoteSkills = setOf("chat") }
        val t = r.handle("mi fai partire un timer da dieci minuti per la pasta", ctx)
        assertThat(t.route).isEqualTo(Route.TOOL_CALL)
        assertThat(t.backend).isEqualTo("local")
        assertThat(t.skillId).isEqualTo("timer")
        assertThat(chat.heard).isEmpty()
        assertThat(r.floorHolder).isNull()

        // No cue: straight to pawn, the LLM never runs.
        val talk = r.handle("raccontami una barzelletta", ctx)
        assertThat(t.localFirst).containsExactly("cue: timer")
        assertThat(talk.localFirst).containsExactly("cue: none")
        assertThat(talk.route).isEqualTo(Route.FALLBACK)
        assertThat(picker.runs).isEqualTo(1)
    }

    @Test fun cuedCommandMidConversationRunsLocallyAndKeepsTheFloor() = runTest {
        val picker = TimerPicker()
        val r = Router(SkillRegistry(skills), listOf(SkillBackend("pawn", "chat"), SelectorBackend("local", picker)))
            .apply { remoteSkills = setOf("chat") }
        r.handle("parliamo", ctx)
        val t = r.handle("ah, e mettimi pure una sveglia tra dieci minuti", ctx)
        assertThat(t.route).isEqualTo(Route.TOOL_CALL)
        assertThat(t.skillId).isEqualTo("timer")
        assertThat(chat.heard).isEmpty()
        assertThat(r.floorHolder).isEqualTo("chat")
    }

    @Test fun cuedTalkStillReachesPawnAndTheLlmRunsOnce() = runTest {
        var runs = 0
        val chatty = ToolSelector { _, _, _ -> runs++; Selection.Reply("Ecco.") }
        val flaky = FlakyChat()
        val r = Router(SkillRegistry(skills + flaky), listOf(SkillBackend("pawn", "flaky"), SelectorBackend("local", chatty)))
            .apply { remoteSkills = setOf("flaky") }
        val t = r.handle("qual è il miglior timer da cucina da comprare", ctx)
        assertThat(t.route).isEqualTo(Route.FALLBACK)
        assertThat(t.backend).isEqualTo("pawn")
        assertThat(runs).isEqualTo(1)
        assertThat(t.localFirst).containsExactly("cue: timer", "local: answered in words")

        // pawn-server down: the LLM's answer from the local-first pass is reused, not asked again.
        flaky.online = false
        val down = r.handle("qual è il miglior timer da cucina da comprare", ctx)
        assertThat(down.route).isEqualTo(Route.LLM_REPLY)
        assertThat(down.backend).isEqualTo("local")
        assertThat(runs).isEqualTo(2)
    }

    @Test fun cuesMatchWholeWordsAndStems() {
        val reg = SkillRegistry(skills + com.pawnai.assistant.skills.phone.PhoneSkill())
        assertThat(reg.cuedSkill("puoi impostare un Timer?", Lang.IT)).isEqualTo("timer")
        assertThat(reg.cuedSkill("smetti di condividere la posizione", Lang.IT)).isEqualTo("phone")
        assertThat(reg.cuedSkill("ho visto un timeriano", Lang.IT)).isNull()
        assertThat(reg.cuedSkill("start two timers", Lang.EN)).isEqualTo("timer")
        assertThat(reg.cuedSkill("che ore sono", Lang.IT, exclude = setOf("clock"))).isNull()
    }
}
