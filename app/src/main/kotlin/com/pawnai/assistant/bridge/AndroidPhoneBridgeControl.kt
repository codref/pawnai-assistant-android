package com.pawnai.assistant.bridge

import android.content.Context
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.sdk.PhoneBridgeControl
import com.pawnai.assistant.sdk.PhoneShareStatus

/**
 * Voice control of the phone bridge. Turning things off always works; turning a category on needs
 * its permissions (granted from the settings screen, never from a voice command) and a registered
 * device, so this only switches on what can actually collect.
 */
class AndroidPhoneBridgeControl(context: Context) : PhoneBridgeControl {
    private val app = context.applicationContext
    private val bridge get() = (app as PawnApp).bridge

    override fun status(): PhoneShareStatus {
        val s = bridge.settings.current
        return PhoneShareStatus(s.registered, s.enabled, s.categories.map { it.wire }.toSet())
    }

    override fun setEnabled(on: Boolean): Boolean {
        if (on && !bridge.settings.current.registered) return false
        bridge.setEnabled(on)
        return true
    }

    override fun setCategory(category: String, on: Boolean): Boolean {
        val kind = EventKind.of(category) ?: return false
        if (on && !canCollect(kind)) return false
        bridge.setCategory(kind, on)
        return true
    }

    private fun canCollect(kind: EventKind): Boolean =
        bridge.settings.current.registered &&
            BridgePermissions.missingRuntime(app, kind).isEmpty() &&
            (!BridgePermissions.needsListener(kind) || PawnNotificationListener.hasAccess(app))
}
