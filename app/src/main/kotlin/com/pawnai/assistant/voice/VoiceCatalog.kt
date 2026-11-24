package com.pawnai.assistant.voice

import android.speech.tts.Voice

/** A voice the user can pick, described in plain words. */
data class VoiceInfo(val id: String?, val name: String, val traits: String)

object VoiceCatalog {
    /** Kokoro v1.0 speakers worth offering for an Italian assistant, with their sherpa-onnx speaker ids. */
    private val kokoro = listOf(
        Triple("im_nicola", 36, "Male · native Italian"),
        Triple("if_sara", 35, "Female · native Italian"),
        Triple("am_michael", 16, "Male · American English voice, Italian with an accent"),
        Triple("af_heart", 3, "Female · American English voice, Italian with an accent"),
        Triple("bm_george", 26, "Male · British English voice, Italian with an accent"),
        Triple("bf_emma", 21, "Female · British English voice, Italian with an accent"),
        Triple("em_alex", 29, "Male · Spanish voice, Italian with a light accent"),
        Triple("ef_dora", 28, "Female · Spanish voice, Italian with a light accent"),
        Triple("pm_alex", 43, "Male · Portuguese voice, Italian with an accent"),
        Triple("ff_siwis", 30, "Female · French voice, Italian with an accent"),
    )

    val kokoroVoices: List<VoiceInfo> = kokoro.map { (id, _, traits) -> VoiceInfo(id, id.substringAfter('_').replaceFirstChar { it.uppercase() }, traits) }

    fun kokoroSpeaker(id: String?): Int = kokoro.firstOrNull { it.first == id }?.second ?: 36

    /** Google voices: Android publishes no gender, so describe what it does publish. */
    fun google(voices: Collection<Voice>, lang: String): List<VoiceInfo> =
        listOf(VoiceInfo(null, "System default", "Whatever Android's TTS settings pick for this language")) +
            voices.filter { it.locale.language == lang && "notInstalled" !in it.features }
                .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
                .map { VoiceInfo(it.name, googleName(it), googleTraits(it)) }

    private fun googleName(v: Voice): String {
        // it-it-x-itc-local → "Voice ITC"
        val tag = Regex("-x-([a-z]+)-").find(v.name)?.groupValues?.get(1)
        return if (tag != null) "Voice ${tag.uppercase()}" else v.name
    }

    private fun googleTraits(v: Voice) = buildList {
        add(v.locale.displayName)
        add(if (v.isNetworkConnectionRequired) "network (better, needs data)" else "on-device")
        add(when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> "very high quality"
            v.quality >= Voice.QUALITY_HIGH -> "high quality"
            else -> "normal quality"
        })
    }.joinToString(" · ")
}
