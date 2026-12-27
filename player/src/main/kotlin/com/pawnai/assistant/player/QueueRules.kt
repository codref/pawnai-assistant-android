package com.pawnai.assistant.player

import com.pawnai.assistant.sdk.RepeatMode
import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What follows what, and where a track starts: the portal's rules (`portal/src/lib/queue.ts`). */
object QueueRules {
    /**
     * The entry after [key], or "" to stop. [auto] = the track ended by itself, which is when "repeat
     * one" applies; pressing next always moves on. Articles without a narration are skipped.
     */
    fun nextKey(entries: List<QueueEntry>, key: String, repeat: RepeatMode, auto: Boolean): String {
        val i = entries.indexOfFirst { it.key == key }
        if (i < 0) return ""
        if (auto && repeat == RepeatMode.ONE) return key
        for (step in 1..entries.size) {
            val j = i + step
            if (j >= entries.size && repeat != RepeatMode.ALL) return ""
            val e = entries[j % entries.size]
            if (e.audio) return e.key
        }
        return ""
    }

    /** The entry before [key], or "" when it is the first. */
    fun prevKey(entries: List<QueueEntry>, key: String, repeat: RepeatMode): String {
        val i = entries.indexOfFirst { it.key == key }
        if (i < 0) return ""
        for (step in 1..entries.size) {
            val j = i - step
            if (j < 0 && repeat != RepeatMode.ALL) return ""
            val e = entries[Math.floorMod(j, entries.size)]
            if (e.audio) return e.key
        }
        return ""
    }

    /** Second to start [entry] at: the queue's own position, else its resume point. */
    fun startAt(entry: QueueEntry, queuePosition: Double = 0.0): Double {
        val at = if (queuePosition > 1) queuePosition else if (entry.resumes) entry.resumeS else 0.0
        val end = entry.seconds ?: 0.0
        return if (end > 0 && at >= end - 5) 0.0 else at
    }

    /** Seconds still to play, from [positionS] into the current entry. */
    fun remainingS(state: QueueState, positionS: Double): Double {
        val at = state.index.takeIf { it >= 0 } ?: return 0.0
        return state.entries.drop(at).sumOf { it.seconds ?: 0.0 } - positionS
    }

    /**
     * The same edit the server makes (`pawn_server/core/player.py`), done here at once so the screen
     * answers the finger, and the only one there is while offline.
     */
    fun edit(s: QueueState, edit: QueueEdit, random: Random = Random): QueueState {
        val at = s.index
        val next = when (edit) {
            is QueueEdit.Replace -> {
                val fresh = edit.entries.take(MAX_ENTRIES)
                val start = fresh.getOrNull(edit.index.coerceIn(0, (fresh.size - 1).coerceAtLeast(0)))
                val base = s.copy(
                    entries = fresh, original = emptyList(), currentKey = start?.key.orEmpty(),
                    positionS = if (start == null) 0.0 else edit.positionS.coerceAtLeast(0.0), playing = edit.play && start != null,
                )
                if (s.shuffle && fresh.isNotEmpty()) shuffle(base, true, random, fresh = true) else base
            }
            is QueueEdit.Insert -> {
                val fresh = edit.entries.take((MAX_ENTRIES - s.entries.size).coerceAtLeast(0))
                val where = if (edit.next && at >= 0) at + 1 else s.entries.size
                s.copy(
                    entries = s.entries.take(where) + fresh + s.entries.drop(where),
                    original = if (s.original.isEmpty()) emptyList() else s.original + fresh.map { it.key },
                    currentKey = if (at < 0) fresh.firstOrNull()?.key.orEmpty() else s.currentKey,
                    positionS = if (at < 0) 0.0 else s.positionS,
                )
            }
            is QueueEdit.Remove -> {
                val kept = s.entries.filterNot { it.key in edit.keys }
                if (s.currentKey !in edit.keys) s.copy(entries = kept) else {
                    val heir = s.entries.drop(at.coerceAtLeast(0)).firstOrNull { it.key !in edit.keys } ?: kept.lastOrNull()
                    s.copy(entries = kept, currentKey = heir?.key.orEmpty(), positionS = 0.0)
                }
            }
            is QueueEdit.Move -> {
                val moving = s.entry(edit.key) ?: return s
                val rest = s.entries.filterNot { it.key == edit.key }
                val where = rest.indexOfFirst { it.key == edit.before }.takeIf { it >= 0 } ?: rest.size
                s.copy(entries = rest.take(where) + moving + rest.drop(where))
            }
            QueueEdit.Clear -> s.copy(entries = emptyList(), original = emptyList(), currentKey = "", positionS = 0.0, holder = null)
            QueueEdit.ClearPlayed -> if (at > 0) s.copy(entries = s.entries.drop(at)) else s
            is QueueEdit.Shuffle -> shuffle(s, edit.on, random)
            is QueueEdit.Repeat -> s.copy(repeat = edit.mode)
        }
        return if (next.entries.isEmpty()) next.copy(playing = false) else next
    }

    /**
     * What is behind the current track stays as it was heard; what comes is shuffled. In a [fresh] queue
     * nothing was heard: the current track goes first, then all the others. Off = the old order back.
     */
    private fun shuffle(s: QueueState, on: Boolean, random: Random, fresh: Boolean = false): QueueState {
        if (on) {
            val head = if (fresh) listOfNotNull(s.current) else s.entries.take(s.index + 1)
            return s.copy(entries = head + (s.entries - head.toSet()).shuffled(random), original = s.entries.map { it.key }, shuffle = true)
        }
        if (s.original.isEmpty()) return s.copy(shuffle = false)
        val order = s.original.withIndex().associate { (n, k) -> k to n }
        return s.copy(entries = s.entries.sortedBy { order[it.key] ?: order.size }, original = emptyList(), shuffle = false)
    }

    /** As the server allows. */
    const val MAX_ENTRIES = 500
}

/** A change to the queue: made here at once, then sent. */
sealed interface QueueEdit {
    data class Replace(val entries: List<QueueEntry>, val index: Int = 0, val positionS: Double = 0.0, val play: Boolean = true) : QueueEdit
    data class Insert(val entries: List<QueueEntry>, val next: Boolean) : QueueEdit
    data class Remove(val keys: Set<String>) : QueueEdit
    /** [before] = "" puts it last. */
    data class Move(val key: String, val before: String) : QueueEdit
    data object Clear : QueueEdit
    data object ClearPlayed : QueueEdit
    data class Shuffle(val on: Boolean) : QueueEdit
    data class Repeat(val mode: RepeatMode) : QueueEdit

    /** Body of `POST …/player/queue`; [serverKey] turns a key given here into the server's. */
    fun body(serverKey: (String) -> String = { it }): JsonObject = buildJsonObject {
        when (val e = this@QueueEdit) {
            is Replace -> {
                put("op", "replace"); put("item_ids", ids(e.entries)); put("index", e.index)
                put("position_s", e.positionS); put("play", e.play); put("claim", e.play)
            }
            is Insert -> { put("op", if (e.next) "next" else "add"); put("item_ids", ids(e.entries)) }
            is Remove -> { put("op", "remove"); put("keys", JsonArray(e.keys.map { JsonPrimitive(serverKey(it)) })) }
            is Move -> { put("op", "move"); put("key", serverKey(e.key)); put("before", if (e.before.isEmpty()) "" else serverKey(e.before)) }
            Clear -> put("op", "clear")
            ClearPlayed -> put("op", "clear_played")
            is Shuffle -> { put("op", "shuffle"); put("value", if (e.on) "on" else "off") }
            is Repeat -> { put("op", "repeat"); put("value", e.mode.wire) }
        }
    }

    private fun ids(entries: List<QueueEntry>) = JsonArray(entries.take(QueueRules.MAX_ENTRIES).map { JsonPrimitive(it.itemId) })
}
