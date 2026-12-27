package com.pawnai.assistant.playback

import android.content.Context
import android.util.Log
import com.pawnai.assistant.bridge.DeviceSession
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.sdk.strings
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The user's liked items (the playlist "Liked" on the server). A heart answers at once; the server hears when it can. */
class Likes(context: Context, private val device: DeviceSession) {
    private val prefs = context.getSharedPreferences("likes", Context.MODE_PRIVATE)
    private val _items = MutableStateFlow(prefs.getStringSet(KEY_ITEMS, null).orEmpty().toSet())
    /** Item ids. */
    val items: StateFlow<Set<String>> = _items.asStateFlow()
    private val sending = Mutex()

    fun has(itemId: String) = itemId in _items.value

    suspend fun set(itemId: String, on: Boolean) {
        store(if (on) _items.value + itemId else _items.value - itemId)
        waiting = waiting - (if (on) "-$itemId" else "+$itemId") + (if (on) "+$itemId" else "-$itemId")
        sync()
    }

    /** Send what is waiting, then take the server's list. */
    suspend fun sync() = sending.withLock {
        if (!device.linked) return@withLock
        try {
            var answer: JsonObject? = null
            for (w in waiting) {
                try {
                    answer = device.post("/media/liked", buildJsonObject { put("item_id", w.drop(1)); put("liked", w.startsWith("+")) })
                } catch (e: PhoneBridgeException) {
                    if (e.transient) throw e // else: the item is gone, or an old server; do not ask for ever
                }
                waiting = waiting - w
            }
            store((answer ?: device.get("/media/liked")).strings("item_ids").toSet())
        } catch (e: IOException) {
            Log.i("PawnQueue", "likes: ${e.message}")
        }
    }

    private fun store(ids: Set<String>) {
        _items.value = ids
        prefs.edit().putStringSet(KEY_ITEMS, ids).apply()
    }

    /** "+id" / "-id", not sent yet. */
    private var waiting: Set<String>
        get() = prefs.getStringSet(KEY_WAITING, null).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet(KEY_WAITING, v).apply()

    private companion object {
        const val KEY_ITEMS = "items"
        const val KEY_WAITING = "waiting"
    }
}
