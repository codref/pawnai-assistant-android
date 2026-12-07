package com.pawnai.assistant.playback

import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.MediaLibrary
import com.pawnai.assistant.sdk.MediaResolved
import com.pawnai.assistant.skills.media.MediaWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** pawn-server's library through the phone-bridge registration (the device token). */
class AndroidMediaLibrary(private val app: PawnApp) : MediaLibrary {
    override fun linked() = app.bridgeSettings.current.registered && app.bridgeClient.configured

    override suspend fun resolve(target: Map<String, Any>, lang: Lang): MediaResolved = withContext(Dispatchers.IO) {
        val s = app.bridgeSettings.current
        val body = JsonObject(target.mapValues { (_, v) -> if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString()) })
        val o = app.bridgeClient.mediaResolve(s.deviceId, app.bridgeSettings.deviceToken, body, lang.code)
        MediaWire.resolved(o, app.bridgeClient::mediaUrl)
    }
}
