package com.pawnai.assistant.settings

import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.skills.pawn.PawnServerException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** What the console shows about pawn-server. */
sealed interface ServerStatus {
    /** No URL in Settings › Pawn server. */
    data object Unconfigured : ServerStatus
    /** First probe still running (later probes keep showing the last result). */
    data object Checking : ServerStatus
    data class Online(val millis: Long) : ServerStatus
    /** Reachable, but the token is missing or refused. */
    data class Unauthorized(val code: Int) : ServerStatus
    data class Offline(val reason: String) : ServerStatus
}

/**
 * Cheap reachability + auth probe: `GET /v1/pawn/models` with the stored token. It touches no
 * conversation and no model, so it can run every few seconds while the console is on screen.
 */
class ServerHealth(private val server: ServerSettings) {
    private val _status = MutableStateFlow<ServerStatus>(if (server.configured) ServerStatus.Checking else ServerStatus.Unconfigured)
    val status: StateFlow<ServerStatus> = _status
    private val _checking = MutableStateFlow(false)
    /** A probe is in flight (to pulse the indicator without hiding the last result). */
    val checking: StateFlow<Boolean> = _checking
    private val lock = Mutex()

    suspend fun check() {
        if (!lock.tryLock()) return // one probe at a time; a tap during a probe is a no-op
        try {
            val url = server.url
            if (url.isBlank()) { _status.value = ServerStatus.Unconfigured; return }
            if (_status.value == ServerStatus.Unconfigured) _status.value = ServerStatus.Checking
            _checking.value = true
            val t0 = System.nanoTime()
            _status.value = withContext(Dispatchers.IO) {
                try {
                    PawnServerClient(url, server.token, 5_000).models()
                    ServerStatus.Online((System.nanoTime() - t0) / 1_000_000)
                } catch (e: PawnServerException) {
                    when (val code = e.code) {
                        401, 403 -> ServerStatus.Unauthorized(code)
                        // Older servers without the models endpoint: the server answered, so it is up.
                        404 -> ServerStatus.Online((System.nanoTime() - t0) / 1_000_000)
                        null -> ServerStatus.Offline("unreachable")
                        else -> ServerStatus.Offline("HTTP $code")
                    }
                } catch (e: Exception) {
                    ServerStatus.Offline(e.message ?: e.javaClass.simpleName)
                }
            }
        } finally {
            _checking.value = false
            lock.unlock()
        }
    }
}
