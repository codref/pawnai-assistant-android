package com.pawnai.assistant.sdk

data class Match(
    val skillId: String,
    val intent: IntentSpec,
    val slots: Map<String, Any>,
    val fuzzy: Boolean,
    /** The template that matched (or the closest variant for fuzzy matches). */
    val template: String,
) {
    fun toInvocation(lang: Lang, utterance: String) = Invocation(
        skillId, intent.id, slots, lang, utterance,
        if (fuzzy) Invocation.Source.FUZZY else Invocation.Source.FAST_PATH,
    )
}

/**
 * Deterministic fast path. Exact template matches win; the most specific template (most literal
 * text) wins ties. Slot-free templates also match fuzzily (STT typos: "che ore sonno").
 * Utterances are only matched against templates of their own language.
 */
class IntentMatcher(skills: List<Skill>, private val fuzzyThreshold: Double = 0.85) {

    private class Entry(val skillId: String, val intent: IntentSpec, val template: Template)

    private val byLang: Map<Lang, List<Entry>> = Lang.entries.associateWith { lang ->
        skills.flatMap { skill ->
            skill.intents.flatMap { intent ->
                intent.phrases[lang].orEmpty().map { Entry(skill.manifest.id, intent, Template.parse(it, intent)) }
            }
        }
    }

    /** [only] restricts matching to these intent ids (used while a skill holds the floor). */
    fun match(utterance: String, lang: Lang, only: Set<String>? = null): Match? {
        val text = Text.stripFillers(Text.normalize(utterance), lang)
        if (text.isEmpty()) return null
        val entries = byLang.getValue(lang).filter { only == null || it.intent.id in only }
        val input = "$text "

        var best: Pair<Match, Int>? = null
        for (e in entries) {
            val m = e.template.regex.matchEntire(input) ?: continue
            val slots = mutableMapOf<String, Any>()
            var ok = true
            for (name in e.template.slotNames) {
                val raw = m.groups[name]?.value?.trim() ?: continue
                val value = e.intent.slot(name)!!.type.parse(raw, lang)
                if (value == null) { ok = false; break }
                slots[name] = value
            }
            if (!ok) continue
            if (best == null || e.template.specificity > best.second) {
                best = Match(e.skillId, e.intent, slots, fuzzy = false, template = e.template.source) to e.template.specificity
            }
        }
        best?.let { return it.first }

        var fuzzy: Pair<Match, Double>? = null
        for (e in entries) for (v in e.template.variants) {
            val score = Text.similarity(text, v)
            if (score >= fuzzyThreshold && (fuzzy == null || score > fuzzy.second)) {
                fuzzy = Match(e.skillId, e.intent, emptyMap(), fuzzy = true, template = v) to score
            }
        }
        return fuzzy?.first
    }
}
