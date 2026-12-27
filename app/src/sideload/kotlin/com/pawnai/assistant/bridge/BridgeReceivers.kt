package com.pawnai.assistant.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.pawn
import com.pawnai.assistant.phonebridge.EventKind

/**
 * Wakes the app on a new SMS or the end of a call. Starting the process (re)registers the provider
 * observers (AppContainer.onCreate), which queue the row once it is written; the expedited upload follows.
 */
class BridgeEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.pawn
        val state = app.bridgeSettings.current
        val kind = when (intent.action) {
            "android.provider.Telephony.SMS_RECEIVED" -> EventKind.SMS
            TelephonyManager.ACTION_PHONE_STATE_CHANGED ->
                if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) == TelephonyManager.EXTRA_STATE_IDLE) EventKind.CALL else return
            else -> return
        }
        if (!state.isOn(kind) || !state.registered) return
        app.bridge.apply()
        BridgeWork.now(context)
    }
}

/** Same as [BridgeEventReceiver]; separate component because the SMS one is guarded by BROADCAST_SMS. */
class BridgeCallReceiver : BroadcastReceiver() {
    private val delegate = BridgeEventReceiver()
    override fun onReceive(context: Context, intent: Intent) = delegate.onReceive(context, intent)
}
