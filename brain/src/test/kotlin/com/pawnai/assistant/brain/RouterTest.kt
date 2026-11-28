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

    @Test fun allFixturesTogetherHaveNoCrossSkillConflicts() =
        Fixtures.assertFastPath(
            listOf(CoreSkill(), ClockSkill(), TimerSkill(), com.pawnai.assistant.skills.handsfree.HandsFreeSkill(), com.pawnai.assistant.skills.phone.PhoneSkill(), com.pawnai.assistant.skills.pawn.PawnSkill()),
            listOf("core", "clock", "timer", "handsfree", "phone", "pawn").flatMap { Fixtures.resource("fixtures/$it.fixtures") },
        )

    /** pawnai contracts/utterances/shared.fixtures: the Linux assistant must route these the same way. */
    @Test fun sharedUtterancesMatchTheLinuxAssistant() =
        Fixtures.assertFastPath(
            listOf(CoreSkill(), ClockSkill(), TimerSkill(), com.pawnai.assistant.skills.handsfree.HandsFreeSkill(), com.pawnai.assistant.skills.phone.PhoneSkill(), com.pawnai.assistant.skills.pawn.PawnSkill()),
            Fixtures.resource("contracts/utterances/shared.fixtures"),
        )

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

    @Test fun toolSelectorThenFallbackThenUnknown() = runTest {
        val selector = ToolSelector { _, lang, reg ->
            Invocation("clock", "clock.date", emptyMap(), lang, "", Invocation.Source.TOOL_CALL)
                .takeIf { reg.skill("clock") != null }?.let { Selection.Call(it) }
        }
        assertThat(Router(SkillRegistry(skills), selector).handle("in che data siamo arrivati", ctx).route)
            .isEqualTo(Route.TOOL_CALL)

        val withFallback = Router(SkillRegistry(skills), fallbackSkillId = "chat")
        val fb = withFallback.handle("raccontami una barzelletta", ctx)
        assertThat(fb.route).isEqualTo(Route.FALLBACK)
        assertThat(withFallback.floorHolder).isEqualTo("chat")

        val unknown = Router(SkillRegistry(skills)).handle("raccontami una barzelletta", ctx)
        assertThat(unknown.route).isEqualTo(Route.UNKNOWN)
    }

    @Test fun llmWordsOnlyWithoutFallback() = runTest {
        val talker = ToolSelector { _, _, _ -> Selection.Reply("Ecco una barzelletta.") }
        val local = Router(SkillRegistry(skills), talker).handle("raccontami una barzelletta", ctx)
        assertThat(local.route).isEqualTo(Route.LLM_REPLY)
        assertThat((local.result.speech as Speech.Text).text).isEqualTo("Ecco una barzelletta.")

        val server = Router(SkillRegistry(skills), talker, fallbackSkillId = "chat").handle("raccontami una barzelletta", ctx)
        assertThat(server.route).isEqualTo(Route.FALLBACK)
    }
}
