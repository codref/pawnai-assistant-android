package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.CircuitBreaker
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class RemoteGateTest {
    private var t = 0L
    private val gate = RemoteGate({ "http://s" }, CircuitBreaker { t })

    @Test fun unreachableSkipsEveryRoleForAMinute() {
        gate.failed(EdgeRole.LLM, EdgeException("unreachable: refused", unreachable = true))
        assertThat(gate.unavailable(EdgeRole.ASR)).startsWith("unreachable: refused; retrying in 60 s")
        t += 60_001
        assertThat(gate.unavailable(EdgeRole.ASR)).isNull()
    }

    @Test fun anErrorSkipsOnlyThatRole() {
        gate.failed(EdgeRole.PHRASE, EdgeException("HTTP 500: boom", status = 500))
        assertThat(gate.unavailable(EdgeRole.PHRASE)).contains("20 s")
        assertThat(gate.unavailable(EdgeRole.LLM)).isNull()
        gate.ok(EdgeRole.PHRASE)
        assertThat(gate.unavailable(EdgeRole.PHRASE)).isNull()
    }

    @Test fun noServer() {
        assertThat(RemoteGate({ "" }).unavailable(EdgeRole.LLM)).isEqualTo("no server configured")
    }
}
