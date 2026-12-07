package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.CircuitBreaker

/** The edge roles that can fail on their own. */
enum class EdgeRole(val key: String) { LLM("llm"), PHRASE("phrase"), ASR("asr"), TTS("tts") }

/**
 * When to skip pawn-server for one [EdgeRole]. An unreachable server trips the whole server for
 * [downUnreachableMs] (every role skips it); any other failure trips only that role for
 * [downErrorMs]. A success clears both. Port of the Linux `RemoteGate`.
 */
class RemoteGate(
    private val url: () -> String,
    val breaker: CircuitBreaker = CircuitBreaker(),
    private val downUnreachableMs: Long = 60_000,
    private val downErrorMs: Long = 20_000,
) {
    /** Called after a trip (e.g. to warm the local model while the server is out). */
    var onTrip: (EdgeRole, Throwable) -> Unit = { _, _ -> }

    private fun roleKey(role: EdgeRole) = url() + "#" + role.key

    /** Why [role] should not try the server now, or null. Cheap: no network. */
    fun unavailable(role: EdgeRole): String? {
        val u = url()
        if (u.isBlank()) return "no server configured"
        return breaker.open(u) ?: breaker.open(roleKey(role))
    }

    fun failed(role: EdgeRole, e: Throwable) {
        val unreachable = (e as? EdgeException)?.unreachable == true
        if (unreachable) breaker.trip(url(), e.message ?: "server unreachable", downUnreachableMs)
        else breaker.trip(roleKey(role), e.message ?: "error", downErrorMs)
        onTrip(role, e)
    }

    fun ok(role: EdgeRole) {
        breaker.reset(url())
        breaker.reset(roleKey(role))
    }
}
