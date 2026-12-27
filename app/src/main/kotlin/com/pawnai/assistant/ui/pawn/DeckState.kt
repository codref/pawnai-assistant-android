package com.pawnai.assistant.ui.pawn

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.ui.hud.Pawn

/** One pickable block: the turn it belongs to ([TurnEntry.atMillis]) and its index among that turn's blocks. */
data class Pick(val turnAt: Long, val index: Int)

/** A line the deck writes itself (command feedback, help), never sent anywhere. */
data class DeckNote(val atMillis: Long, val text: String, val color: Color = Pawn.Muted)

/** A pinned block and where it came from. */
data class Pin(val pick: Pick, val block: Block)

/**
 * The Pawn deck's own state: selection, pins, notes and the local "clear" mark. Owned by the activity,
 * so it survives the page being disposed when the pager is two pages away.
 */
class DeckState {
    val picked = mutableStateMapOf<Pick, Block>()
    var selecting by mutableStateOf(false)
    val pins = mutableStateListOf<Pin>()
    val notes = mutableStateListOf<DeckNote>()
    /** Turns at or before this are hidden on the deck (`/clear`); the brain keeps them. */
    var clearedAt by mutableLongStateOf(0L)
    var sheetOpen by mutableStateOf(false)
    var pending by mutableStateOf<String?>(null)

    fun toggle(pick: Pick, block: Block) {
        if (picked.remove(pick) == null) picked[pick] = block
        if (picked.isEmpty()) selecting = false
    }

    fun startPicking(pick: Pick? = null, block: Block? = null) {
        selecting = true
        if (pick != null && block != null) picked[pick] = block
    }

    fun endPicking() { picked.clear(); selecting = false }

    /** The selection in reading order: older turns first, blocks top to bottom. */
    fun pickedInOrder(): List<Block> = picked.entries
        .sortedWith(compareBy({ it.key.turnAt }, { it.key.index }))
        .map { it.value }

    fun pinPicked() {
        val have = pins.map { it.pick }.toSet()
        picked.entries.sortedWith(compareBy({ it.key.turnAt }, { it.key.index }))
            .filter { it.key !in have }
            .forEach { pins += Pin(it.key, it.value) }
        endPicking()
    }

    fun note(text: String, color: Color = Pawn.Muted) { notes += DeckNote(System.currentTimeMillis(), text, color) }
}

/** Everything a turn shows that can be picked: the spoken reply, then the on-screen detail. */
fun pickable(t: TurnEntry): List<Block> {
    val body = (t.card as? Card.Message)?.body
    return splitBlocks(t.reply) + (body?.let(::splitBlocks) ?: emptyList())
}
