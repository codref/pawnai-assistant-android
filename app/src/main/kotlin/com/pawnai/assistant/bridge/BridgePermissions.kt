package com.pawnai.assistant.bridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.pawnai.assistant.phonebridge.EventKind

/** What each category needs before it can collect anything, in this build flavor. */
object BridgePermissions {
    fun runtime(kind: EventKind): List<String> = when (kind) {
        EventKind.LOCATION -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
        else -> FlavorBridge.permissionsFor(kind)
    }

    fun needsListener(kind: EventKind) = FlavorBridge.needsListener(kind)

    fun missingRuntime(context: Context, kind: EventKind) =
        runtime(kind).filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    fun hasBackgroundLocation(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Empty when [kind] can collect; otherwise a short reason for the settings screen. */
    fun problem(context: Context, kind: EventKind): String = when {
        missingRuntime(context, kind).isNotEmpty() -> "permission not granted"
        needsListener(kind) && !PawnNotificationListener.hasAccess(context) -> "needs notification access"
        kind == EventKind.LOCATION && !hasBackgroundLocation(context) -> "only while Pawn is open (allow location \"all the time\")"
        else -> ""
    }

    fun listenerSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, PawnNotificationListener.component(context).flattenToString())
}
