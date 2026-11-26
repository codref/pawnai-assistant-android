package com.pawnai.assistant.phonebridge

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class CommandRunnerTest {
    private var clock = 1_000L

    private inner class Fake(
        var enabled: Set<String> = LiveTools.all.toSet(),
        var answer: Boolean = true,
        var confirmTakesMs: Long = 0,
        var fail: Exception? = null,
    ) : PhoneTools {
        val ran = mutableListOf<String>()
        var confirms = 0
        override fun available() = enabled
        override suspend fun confirm(command: DeviceCommand, deadlineMs: Long): Boolean {
            confirms++; clock += confirmTakesMs; return answer
        }
        override suspend fun run(command: DeviceCommand): JsonObject? {
            fail?.let { throw it }
            ran += command.tool
            return buildJsonObject { put("battery_pct", 80) }
        }
    }

    private fun cmd(tool: String, expires: Long = 46_000, action: Boolean = false) =
        DeviceCommand("c1", tool, buildJsonObject { put("to", "+39"); put("body", "ciao") }, action, expires)

    @Test fun readToolRunsWithoutConfirmation() = runTest {
        val tools = Fake()
        val r = CommandRunner(tools) { clock }.run(cmd(LiveTools.STATUS_NOW))
        assertThat(r!!.status).isEqualTo(CommandResult.Status.OK)
        assertThat(r.result!!["battery_pct"]).isEqualTo(JsonPrimitive(80))
        assertThat(tools.confirms).isZero()
    }

    @Test fun expiredCommandIsSkippedSilently() = runTest {
        val tools = Fake()
        assertThat(CommandRunner(tools) { clock }.run(cmd(LiveTools.STATUS_NOW, expires = 999))).isNull()
        assertThat(tools.ran).isEmpty()
    }

    @Test fun disabledOrUnknownToolIsAnError() = runTest {
        val tools = Fake(enabled = setOf(LiveTools.STATUS_NOW))
        val runner = CommandRunner(tools) { clock }
        assertThat(runner.run(cmd(LiveTools.LOCATION_NOW))!!.status).isEqualTo(CommandResult.Status.ERROR)
        assertThat(runner.run(cmd("format_disk"))!!.status).isEqualTo(CommandResult.Status.ERROR)
    }

    @Test fun smsNeedsConfirmationEvenIfServerSaysItIsNotAnAction() = runTest {
        val tools = Fake(answer = false)
        val r = CommandRunner(tools) { clock }.run(cmd(LiveTools.SMS_SEND, action = false))
        assertThat(tools.confirms).isEqualTo(1)
        assertThat(r!!.status).isEqualTo(CommandResult.Status.DENIED)
        assertThat(tools.ran).isEmpty()
    }

    @Test fun confirmedActionRuns() = runTest {
        val tools = Fake(answer = true)
        assertThat(CommandRunner(tools) { clock }.run(cmd(LiveTools.SMS_SEND, action = true))!!.status).isEqualTo(CommandResult.Status.OK)
        assertThat(tools.ran).containsExactly(LiveTools.SMS_SEND)
    }

    @Test fun actionConfirmedTooLateIsNeverRun() = runTest {
        val tools = Fake(answer = true, confirmTakesMs = 60_000)
        assertThat(CommandRunner(tools) { clock }.run(cmd(LiveTools.SMS_SEND, action = true))).isNull()
        assertThat(tools.ran).isEmpty()
    }

    @Test fun toolFailureBecomesAnError() = runTest {
        val tools = Fake(fail = IllegalStateException("no fix"))
        val r = CommandRunner(tools) { clock }.run(cmd(LiveTools.LOCATION_NOW))
        assertThat(r).isEqualTo(CommandResult.error("no fix"))
    }

    @Test fun parsesExpiryInEveryServerFormat() {
        assertThat(DeviceCommand.parseTime(JsonPrimitive(1_764_000_000_000))).isEqualTo(1_764_000_000_000)
        assertThat(DeviceCommand.parseTime(JsonPrimitive(1_764_000_000))).isEqualTo(1_764_000_000_000)
        assertThat(DeviceCommand.parseTime(JsonPrimitive("2025-11-24T16:00:00"))).isEqualTo(1_764_000_000_000)
        assertThat(DeviceCommand.parseTime(JsonPrimitive("2025-11-24T17:00:00+01:00"))).isEqualTo(1_764_000_000_000)
        assertThat(DeviceCommand.parseTime(JsonPrimitive("2025-11-24T16:00:00Z"))).isEqualTo(1_764_000_000_000)
        assertThat(DeviceCommand.parseTime(JsonPrimitive("soon"))).isNull()
    }
}
