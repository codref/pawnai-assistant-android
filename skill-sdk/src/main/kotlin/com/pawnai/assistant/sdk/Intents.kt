package com.pawnai.assistant.sdk

/**
 * A declarative intent.
 *
 * Phrase templates (normalised like utterances):
 * - `word`         literal word(s); accents and punctuation are ignored
 * - `{slot}`       a declared slot, parsed by its [SlotType]
 * - `[a b]`        optional; `[a|b]` optional alternatives
 * - `(a|b c)`      required alternatives
 *
 * Example: `"(metti|imposta) [un] timer [di|da] {duration}"`.
 *
 * [raw] patterns match the utterance as heard (case and punctuation kept) and win over templates,
 * for intents marked by punctuation ("nota: …") that normalisation would erase. Named groups fill
 * the slots of the same name, unchanged (still checked by the slot type).
 */
class IntentSpec internal constructor(
    val id: String,
    val description: String,
    val slots: List<SlotSpec>,
    val phrases: Map<Lang, List<String>>,
    /** Offer this intent to the on-device LLM as a tool. */
    val exposeToLlm: Boolean,
    /** Raw-text patterns (see the class doc), per language. */
    val raw: Map<Lang, List<Regex>> = emptyMap(),
    /**
     * The reply may be reworded by the remote phraser (Settings → Brain). Off for replies that must
     * be said verbatim: server answers, confirmations in another language, playback announcements.
     */
    val phrase: Boolean = true,
) {
    fun slot(name: String): SlotSpec? = slots.firstOrNull { it.name == name }
    override fun toString() = "IntentSpec($id)"
}

class IntentBuilder internal constructor(private val id: String) {
    var description: String = ""
    var exposeToLlm: Boolean = true
    /** See [IntentSpec.phrase]. */
    var phrase: Boolean = true
    private val slots = mutableListOf<SlotSpec>()
    private val phrases = mutableMapOf<Lang, MutableList<String>>()
    private val raw = mutableMapOf<Lang, MutableList<Regex>>()

    fun slot(name: String, type: SlotType, description: String, required: Boolean = true) {
        require(SLOT_NAME.matches(name)) { "Slot name '$name' must be alphanumeric, starting with a letter" }
        require(slots.none { it.name == name }) { "Duplicate slot '$name' in $id" }
        slots += SlotSpec(name, type, description, required)
    }

    fun phrases(lang: Lang, vararg templates: String) {
        phrases.getOrPut(lang) { mutableListOf() } += templates
    }

    /** A raw-text pattern: matched against the whole utterance as heard; named groups are slots. */
    fun raw(lang: Lang, vararg patterns: Regex) {
        raw.getOrPut(lang) { mutableListOf() } += patterns
    }

    internal fun build(): IntentSpec {
        require(description.isNotBlank()) { "Intent $id needs a description (it is shown to the LLM)" }
        require(phrases.isNotEmpty() || raw.isNotEmpty() || exposeToLlm) { "Intent $id has no phrases and is hidden from the LLM: unreachable" }
        val spec = IntentSpec(
            id, description, slots.toList(), phrases.mapValues { it.value.toList() }, exposeToLlm,
            raw.mapValues { it.value.toList() }, phrase,
        )
        // Compile every template now so mistakes fail at startup / in unit tests, not mid-conversation.
        for ((_, list) in spec.phrases) for (t in list) Template.parse(t, spec)
        return spec
    }

    private companion object {
        val SLOT_NAME = Regex("[a-zA-Z][a-zA-Z0-9]*")
    }
}

fun intent(id: String, block: IntentBuilder.() -> Unit): IntentSpec = IntentBuilder(id).apply(block).build()
