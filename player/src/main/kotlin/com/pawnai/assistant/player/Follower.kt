package com.pawnai.assistant.player

import kotlin.math.abs

/** What this phone's player has loaded right now. [key] = "" when it has nothing from the queue. */
data class Local(val key: String = "", val itemId: String = "", val positionS: Double = 0.0, val playing: Boolean = false)

/** What the player must do so that it matches the queue. */
sealed interface Order {
    /** Leave the sound alone. */
    data object Keep : Order
    /** Another device has the sound, or the queue is empty. */
    data object Unload : Order
    data class Load(val key: String, val atS: Double, val play: Boolean) : Order
    /** Same track: change only what is not null. */
    data class Adjust(val play: Boolean?, val seekToS: Double?) : Order
}

data class Step(val queue: QueueState, val order: Order, /** Tell the server where we really are. */ val report: Boolean = false)

/**
 * Turns the server's queue into orders for this phone's player: the portal's `apply()` rules.
 *
 * While this phone makes the sound, it is the one that knows the track, the second and whether it
 * plays; the server decides what is queued. Only an order given on another device (a higher
 * `command_seq`, not changed by us) moves the player.
 */
class Follower(val me: String) {
    private var seq = -1

    /** @param first the first state since the app started: a queue that was playing comes back paused. */
    fun follow(local: Local, next: QueueState, first: Boolean = false): Step {
        val ordered = next.commandSeq > seq && next.changedBy != me && seq >= 0
        seq = if (first) next.commandSeq else maxOf(seq, next.commandSeq)
        val entry = next.current
        if (entry == null || !next.heldBy(me)) {
            return Step(next, if (local.key.isEmpty()) Order.Keep else Order.Unload)
        }
        if (local.key.isEmpty()) {
            val play = next.playing && !first
            return Step(next.copy(playing = play), Order.Load(entry.key, QueueRules.startAt(entry, next.positionS), play), report = first && next.playing)
        }
        val here = next.entry(local.key)
        if (here == null) {
            // Someone took our track out: go where the server went.
            val play = if (ordered) next.playing else local.playing
            return Step(next.copy(playing = play), Order.Load(entry.key, QueueRules.startAt(entry, next.positionS), play))
        }
        if (!ordered) {
            val moved = local.key != next.currentKey || local.playing != next.playing
            return Step(next.copy(currentKey = local.key, positionS = local.positionS, playing = local.playing), Order.Keep, report = moved)
        }
        if (entry.key != local.key) return Step(next, Order.Load(entry.key, QueueRules.startAt(entry, next.positionS), next.playing))
        val play = next.playing.takeIf { it != local.playing }
        val seek = next.positionS.takeIf { abs(it - local.positionS) > SEEK_S }
        return Step(next, if (play == null && seek == null) Order.Keep else Order.Adjust(play, seek))
    }

    companion object {
        /** Positions closer than this are the same place: a report takes a moment to travel. */
        const val SEEK_S = 2.0
    }
}

/**
 * Entries queued here get a key of our own until the server answers with its key. Remembers which is
 * which, so an edit made in between still reaches the right entry.
 */
class KeyAlias {
    private val known = mutableMapOf<String, String>()
    private var made = 0

    fun fresh(): String = PREFIX + made++

    fun serverKey(key: String): String = known[key] ?: key

    /** True when the server does not know this key (yet). */
    fun local(key: String): Boolean = key.startsWith(PREFIX) && key !in known

    /** Pair [ours] with the [theirs] the server made of it: same item, in order. */
    fun learn(ours: List<QueueEntry>, theirs: List<QueueEntry>) {
        val taken = ours.map { serverKey(it.key) }.toSet()
        val free = theirs.filterNot { it.key in taken }.groupBy { it.itemId }.mapValues { ArrayDeque(it.value) }
        for (e in ours) if (local(e.key)) free[e.itemId]?.removeFirstOrNull()?.let { known[e.key] = it.key }
    }

    fun clear() = known.clear()

    private companion object {
        const val PREFIX = "here-"
    }
}
