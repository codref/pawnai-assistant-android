package com.pawnai.assistant.bridge

import android.util.Log
import com.pawnai.assistant.PawnApp
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * UnifiedPush (ntfy) wake-ups for live tools. The push never carries data: any message just means
 * "commands are waiting", which the phone then pulls over the authenticated API.
 */
class BridgePushService : PushService() {
    private val bridge get() = (application as PawnApp).bridge

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        bridge.settings.setPushEndpoint(endpoint.url)
        BridgeWork.now(this) // the PUT carries the new endpoint
    }

    override fun onMessage(message: PushMessage, instance: String) {
        Log.i("PawnLink", "push: commands waiting")
        BridgeWork.commands(this)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        bridge.settings.setPushError("push registration failed: $reason")
    }

    override fun onUnregistered(instance: String) {
        bridge.settings.setPushEndpoint("")
        BridgeWork.now(this)
    }
}
