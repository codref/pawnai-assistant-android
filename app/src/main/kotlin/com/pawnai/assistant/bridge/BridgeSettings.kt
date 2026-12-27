package com.pawnai.assistant.bridge

import android.content.Context
import android.content.SharedPreferences
import com.pawnai.assistant.phonebridge.EventKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Snapshot of the bridge's switches and sync status, for the settings screen. */
data class BridgeState(
    val enabled: Boolean = false,
    val categories: Set<EventKind> = emptySet(),
    val deviceId: String = "",
    val notificationPackages: Set<String> = emptySet(),
    val lastSyncMs: Long = 0,
    val lastError: String = "",
    /** Live tools pawn-agent may run on this phone (off by default), see LiveTools. */
    val liveTools: Set<String> = emptySet(),
    /** UnifiedPush endpoint from the distributor (ntfy); empty = not connected. */
    val pushEndpoint: String = "",
    val pushError: String = "",
) {
    val registered get() = deviceId.isNotEmpty()
    fun isOn(kind: EventKind) = enabled && kind in categories
}

/**
 * Phone-bridge preferences. Everything is off by default: the master switch and each category need
 * an explicit opt-in. The device token (issued by pawn-server at registration) is Keystore-encrypted.
 */
class BridgeSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    private val crypto = KeystoreCrypto(ALIAS)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<BridgeState> = _state.asStateFlow()

    val current get() = _state.value
    val deviceToken: String get() {
        val sealed = prefs.getString(KEY_TOKEN, null) ?: return ""
        opened?.let { (from, token) -> if (from == sealed) return token }
        return runCatching { crypto.decrypt(sealed) }.getOrNull().orEmpty().also { if (it.isNotEmpty()) opened = sealed to it }
    }
    /** The last token opened: the Keystore takes tens of milliseconds, and the player asks often. */
    @Volatile private var opened: Pair<String, String>? = null

    /** What the server last got in PUT (categories, endpoint, capabilities); re-sent when it changes. */
    var syncedSignature: String
        get() = prefs.getString(KEY_SIGNATURE, "").orEmpty()
        set(v) = prefs.edit().putString(KEY_SIGNATURE, v).apply()

    /** True when the server's copy of the enabled categories is stale (PUT before the next upload). */
    var categoriesDirty: Boolean
        get() = prefs.getBoolean(KEY_DIRTY, true)
        set(v) = prefs.edit().putBoolean(KEY_DIRTY, v).apply()

    /** Delta cursors for the content-provider collectors (sideload flavor). -1 = not started yet. */
    fun cursor(name: String): Long = prefs.getLong("cursor_$name", -1)
    fun setCursor(name: String, id: Long) = prefs.edit().putLong("cursor_$name", id).apply()

    /** Last time a location / status sample was taken (throttling). */
    fun lastSample(name: String): Long = prefs.getLong("sample_$name", 0)
    fun setLastSample(name: String, ms: Long) = prefs.edit().putLong("sample_$name", ms).apply()

    fun setEnabled(on: Boolean) = update { putBoolean(KEY_ENABLED, on) }

    fun setCategory(kind: EventKind, on: Boolean) = update {
        val now = current.categories.toMutableSet().apply { if (on) add(kind) else remove(kind) }
        putStringSet(KEY_CATEGORIES, now.map { it.wire }.toSet())
        putBoolean(KEY_DIRTY, true)
        if (!on && kind in CURSORED) remove("cursor_${kind.wire}") // re-enabling starts from "now", no backfill
    }

    fun setLiveTool(tool: String, on: Boolean) = update {
        putStringSet(KEY_LIVE, current.liveTools.toMutableSet().apply { if (on) add(tool) else remove(tool) })
        putBoolean(KEY_DIRTY, true)
    }

    fun setPushEndpoint(url: String, error: String = "") = update {
        putString(KEY_ENDPOINT, url); putString(KEY_PUSH_ERROR, error); putBoolean(KEY_DIRTY, true)
    }

    fun setPushError(error: String) = update { putString(KEY_PUSH_ERROR, error) }

    fun setNotificationPackages(pkgs: Set<String>) = update { putStringSet(KEY_PACKAGES, pkgs) }

    fun saveRegistration(deviceId: String, token: String) = update {
        putString(KEY_DEVICE, deviceId)
        putString(KEY_TOKEN, crypto.encrypt(token))
        putBoolean(KEY_DIRTY, true)
        putString(KEY_ERROR, "")
    }

    /** Drops the server identity (after "Forget server data", or when the server no longer knows us). */
    fun clearRegistration() = update {
        remove(KEY_DEVICE); remove(KEY_TOKEN); putBoolean(KEY_DIRTY, true); putBoolean(KEY_ENABLED, false)
    }

    fun recordSync(ok: Boolean, error: String = "") = update {
        if (ok) putLong(KEY_SYNC, System.currentTimeMillis())
        putString(KEY_ERROR, error)
    }

    private inline fun update(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).commit()
        _state.value = read()
    }

    private fun read() = BridgeState(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        categories = prefs.getStringSet(KEY_CATEGORIES, emptySet()).orEmpty().mapNotNull(EventKind::of).toSet(),
        deviceId = prefs.getString(KEY_DEVICE, "").orEmpty(),
        notificationPackages = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toSet(),
        lastSyncMs = prefs.getLong(KEY_SYNC, 0),
        lastError = prefs.getString(KEY_ERROR, "").orEmpty(),
        liveTools = prefs.getStringSet(KEY_LIVE, emptySet()).orEmpty().toSet(),
        pushEndpoint = prefs.getString(KEY_ENDPOINT, "").orEmpty(),
        pushError = prefs.getString(KEY_PUSH_ERROR, "").orEmpty(),
    )

    companion object {
        private const val ALIAS = "pawn-bridge-device-token"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_CATEGORIES = "categories"
        private const val KEY_DEVICE = "device_id"
        private const val KEY_TOKEN = "device_token"
        private const val KEY_DIRTY = "categories_dirty"
        private const val KEY_PACKAGES = "notification_packages"
        private const val KEY_SYNC = "last_sync"
        private const val KEY_ERROR = "last_error"
        private const val KEY_LIVE = "live_tools"
        private const val KEY_ENDPOINT = "push_endpoint"
        private const val KEY_PUSH_ERROR = "push_error"
        private const val KEY_SIGNATURE = "synced_signature"
        private val CURSORED = setOf(EventKind.CALL, EventKind.SMS)
    }
}
