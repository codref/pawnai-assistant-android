package com.pawnai.assistant.bridge

import com.pawnai.assistant.phonebridge.PhoneBridgeClient
import com.pawnai.assistant.sdk.HttpAnswer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** This phone as pawn-server knows it: calls on its own `/v1/devices/{id}` routes, with its own token. */
class DeviceSession(private val settings: BridgeSettings, private val client: PhoneBridgeClient) {
    val linked: Boolean get() = settings.current.registered && client.configured
    val id: String get() = settings.current.deviceId
    /** Its name among the players of the shared queue. */
    val playerId: String get() = "device:$id"

    suspend fun get(path: String): JsonObject = call("GET", path)
    suspend fun post(path: String, body: JsonObject = EMPTY): JsonObject = call("POST", path, body)

    /** [path] is relative to the device ("/player/queue"). Throws when unlinked, unreachable or refused. */
    suspend fun call(method: String, path: String, body: JsonObject? = null): JsonObject =
        withContext(Dispatchers.IO) { blocking(method, path, body) }

    fun blocking(method: String, path: String, body: JsonObject? = null): JsonObject =
        client.call(method, PhoneBridgeClient.devicePath(id) + path, settings.deviceToken, body)

    /** An open event stream; blocking. */
    fun stream(path: String, readMs: Int): HttpAnswer = client.stream(PhoneBridgeClient.devicePath(id) + path, settings.deviceToken, readMs)

    fun absolute(url: String): String = client.mediaUrl(url)

    private companion object {
        val EMPTY = JsonObject(emptyMap())
    }
}
