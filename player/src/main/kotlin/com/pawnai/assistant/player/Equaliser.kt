package com.pawnai.assistant.player

import kotlin.math.sqrt

/** The equaliser's bands and ready-made settings (gains in dB). */
object Equaliser {
    /** Centre of each band, Hz. */
    val BANDS = listOf(60, 150, 400, 1000, 2400, 6000, 14000)
    const val MAX_DB = 12f

    /** Name shown → gains. */
    val PRESETS: Map<String, List<Float>> = linkedMapOf(
        "Flat" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Bass" to listOf(6f, 5f, 2f, 0f, 0f, 0f, 1f),
        "Neon" to listOf(5f, 3f, -1f, -1f, 1f, 4f, 5f),
        "Vocal" to listOf(-3f, -1f, 2f, 4f, 4f, 1f, -1f),
        "Bright" to listOf(-1f, 0f, 0f, 1f, 3f, 5f, 6f),
        "Night" to listOf(-5f, -2f, 1f, 2f, 1f, -1f, -3f),
    )

    /** Where band [i] ends: half-way (by ear) to the next one. */
    fun cutoffHz(i: Int): Float = if (i == BANDS.lastIndex) 20_000f else sqrt(BANDS[i].toFloat() * BANDS[i + 1])

    /** Any saved list → one gain per band, in range. */
    fun fit(gains: List<Float>): List<Float> = List(BANDS.size) { (gains.getOrNull(it) ?: 0f).coerceIn(-MAX_DB, MAX_DB) }

    fun presetOf(gains: List<Float>): String? = PRESETS.entries.firstOrNull { it.value == fit(gains) }?.key

    /** Turned down by the strongest boost, so a boosted band cannot distort. */
    fun headroomDb(gains: List<Float>): Float = -(fit(gains).maxOrNull() ?: 0f).coerceAtLeast(0f)
}
