package com.pawnai.assistant.brain

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The turns the exact fast path did not settle, one JSON object per line, with why each step passed.
 * Not only the "I didn't understand" ones: a misheard command usually ends up in the pawn
 * conversation. Real utterances for pawnai's `contracts/utterances/misheard.fixtures`
 * (`scripts/intent-log.sh` pulls them).
 *
 * What the user said is kept, never the reply. The file stays on the phone; at [maxBytes] it becomes
 * `<name>.1`, replacing the previous one.
 */
class TurnLog(private val file: File, private val maxBytes: Long = 512 * 1024) {

    @Synchronized
    fun add(utterance: String, lang: Lang, turn: Turn, atMillis: Long) {
        if (!wanted(turn)) return
        file.parentFile?.mkdirs()
        if (file.length() >= maxBytes) {
            val old = File(file.path + ".1")
            old.delete()
            file.renameTo(old)
        }
        file.appendText(line(utterance, lang, turn, atMillis).toString() + "\n")
    }

    companion object {
        fun wanted(turn: Turn): Boolean = when (turn.route) {
            Route.EMPTY, Route.FAST_PATH, Route.FLOOR_INTENT, Route.ANSWER, Route.COMMAND -> false
            Route.FLOOR_LOCAL -> turn.invocation?.source == Invocation.Source.FUZZY
            else -> true
        }

        fun line(utterance: String, lang: Lang, turn: Turn, atMillis: Long): JsonObject = buildJsonObject {
            put("at", atMillis)
            put("lang", lang.code)
            put("text", utterance)
            put("route", turn.route.name.lowercase())
            if (turn.rule.isNotEmpty()) put("rule", turn.rule)
            turn.invocation?.let { put("intent", it.intentId) }
            turn.backend?.let { put("backend", it) }
            if (turn.localFirst.isNotEmpty()) put("local_first", JsonArray(turn.localFirst.map(::JsonPrimitive)))
            if (turn.skipped.isNotEmpty()) put("skipped", JsonArray(turn.skipped.map(::JsonPrimitive)))
        }
    }
}
