package com.pawnai.assistant.recorder

import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/** Session ids and chunk file names, as pawnai-recorder writes them: `260223143022_01.flac`. */
object SessionNaming {
    fun sessionId(date: Date = Date(), pattern: String = "yyMMddHHmmss"): String = SimpleDateFormat(pattern, Locale.US).format(date)
    fun chunkFileName(sessionId: String, index: Int, extension: String) = "${sessionId}_${"%02d".format(index)}.$extension"
}

/** `prefix/[conversation/]session/file`, empty segments dropped. */
object ObjectKeyBuilder {
    fun build(filename: String, sessionId: String, conversationId: String? = null, prefix: String = ""): String {
        val parts = mutableListOf<String>()
        segment(prefix)?.let { parts += it }
        if (!conversationId.isNullOrBlank()) segment(conversationId)?.let { parts += it }
        parts += segment(sessionId) ?: sessionId
        parts += File(filename).name
        return parts.joinToString("/")
    }

    private fun segment(v: String) = v.replace('\\', '/').split('/').filter { it.isNotBlank() }.joinToString("/").ifBlank { null }
}

/** URL-safe session labels like `super-cat` (pawnai-recorder's generator). */
object SessionNameGenerator {
    private val adjectives = listOf(
        "amber", "brave", "bright", "calm", "clever", "cosmic", "crisp", "curious", "daring", "eager", "ember", "fancy",
        "gentle", "golden", "happy", "hidden", "jolly", "keen", "lively", "lucky", "merry", "mighty", "misty", "noble",
        "plucky", "quick", "quiet", "rapid", "rusty", "silver", "sleek", "sunny", "super", "swift", "tidy", "vivid",
        "warm", "wild", "witty", "zesty",
    )
    private val nouns = listOf(
        "badger", "beacon", "breeze", "brook", "cat", "cedar", "comet", "crane", "crow", "dolphin", "eagle", "falcon",
        "fern", "finch", "fox", "grove", "hawk", "heron", "island", "kite", "lake", "lotus", "lynx", "maple", "meadow",
        "moon", "otter", "owl", "panda", "pebble", "pine", "raven", "river", "robin", "sparrow", "stone", "tiger", "wave",
        "willow", "wolf",
    )

    fun generate(avoid: Collection<String> = emptySet(), random: Random = Random.Default): String {
        repeat(40) {
            val name = "${adjectives.random(random)}-${nouns.random(random)}"
            if (name !in avoid) return name
        }
        return "${adjectives.random(random)}-${nouns.random(random)}-${random.nextInt(10, 99)}"
    }

    /** A spoken name ("Weekly Sync") → `weekly-sync`. Accents are dropped. */
    fun normalize(input: String): String {
        val plain = Normalizer.normalize(input, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "")
        return plain.trim().lowercase().replace(Regex("[^a-z0-9-]+"), "-").replace(Regex("-+"), "-").trim('-')
    }
}
