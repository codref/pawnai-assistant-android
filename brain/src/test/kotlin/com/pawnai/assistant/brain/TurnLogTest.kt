package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import com.pawnai.assistant.testkit.FakeSkillContext
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TurnLogTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = FakeSkillContext()
    private val registry = SkillRegistry(listOf(ClockSkill(), TimerSkill()))

    @Test fun rejectedTurnSaysWhyEachBackendPassed() = runTest {
        val noDuration = SelectorBackend("remote", { _, _, _ -> Selection.None("timer.set: missing duration") })
        val down = SelectorBackend("local", { _, _, _ -> null }) { "not installed" }
        val turn = Router(registry, listOf(down, noDuration)).handle("fammi quella cosa del timer", ctx)
        assertThat(turn.route).isEqualTo(Route.UNKNOWN)
        assertThat(turn.skipped).containsExactly("local: not installed", "remote: timer.set: missing duration")

        val file = tmp.root.resolve("logs/intent.jsonl")
        TurnLog(file).add("fammi quella cosa del timer", Lang.IT, turn, 7)
        assertThat(file.readText()).isEqualTo(
            """{"at":7,"lang":"it","text":"fammi quella cosa del timer","route":"unknown","rule":"nobody",""" +
                """"skipped":["local: not installed","remote: timer.set: missing duration"]}""" + "\n",
        )
    }

    @Test fun exactCommandsAreNotLoggedButFuzzyOnesAre() = runTest {
        val file = tmp.root.resolve("intent.jsonl")
        val log = TurnLog(file)
        val r = Router(registry)
        for (said in listOf("che ore sono", "", "che ore sonno")) log.add(said, Lang.IT, r.handle(said, ctx), 0)
        assertThat(file.readLines()).singleElement().asString().contains("che ore sonno", "\"route\":\"fuzzy\"", "clock.time")
    }

    @Test fun aFullFileIsRotatedOnce() = runTest {
        val file = tmp.root.resolve("intent.jsonl")
        val log = TurnLog(file, maxBytes = 1)
        val turn = Router(registry).handle("boh", ctx)
        for (said in listOf("uno", "due", "tre")) log.add(said, Lang.IT, turn, 0)
        assertThat(file.readText()).contains("tre")
        assertThat(tmp.root.resolve("intent.jsonl.1").readText()).contains("due")
        assertThat(tmp.root.list()).hasSize(2)
    }
}
