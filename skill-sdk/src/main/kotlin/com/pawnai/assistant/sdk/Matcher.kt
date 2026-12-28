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
 * Deterministic fast path, in order: the utterance as heard ([Skill.rawMatch], [IntentSpec.raw]);
 * each skill's [Skill.fastMatch] in registration order; exact templates, the most specific (most
 * literal text) first; weak [Skill.rawMatch] hits; and slot-free templates matched fuzzily (STT
 * typos: "che ore sonno").
 * Utterances are only matched against templates of their own [Lang.canonical] language.
 */
class IntentMatcher(private val skills: List<Skill>, private val fuzzyThreshold: Double = 0.85) {

    private class Entry(val skillId: String, val intent: IntentSpec, val template: Template)

    private val byLang: Map<Lang, List<Entry>> = Lang.entries.associateWith { lang ->
        skills.flatMap { skill ->
            skill.intents.flatMap { intent ->
                intent.phrases[lang].orEmpty().map { Entry(skill.manifest.id, intent, Template.parse(it, intent)) }
            }
        }
    }

    private val rawByLang: Map<Lang, List<Pair<String, IntentSpec>>> = Lang.entries.associateWith { lang ->
        skills.flatMap { skill ->
            skill.intents.filter { !it.raw[lang].isNullOrEmpty() }.map { skill.manifest.id to it }
        }
    }

    private fun matchRaw(utterance: String, lang: Lang, only: Set<String>?): Match? {
        for ((skillId, intent) in rawByLang.getValue(lang.canonical)) {
            if (only != null && intent.id !in only) continue
            for (re in intent.raw.getValue(lang.canonical)) {
                val m = re.matchEntire(utterance) ?: continue
                val slots = mutableMapOf<String, Any>()
                var ok = true
                for (spec in intent.slots) {
                    val value = runCatching { m.groups[spec.name]?.value }.getOrNull() ?: continue
                    val parsed = spec.type.parse(value, lang)
                    if (parsed == null) { ok = false; break }
                    slots[spec.name] = parsed
                }
                if (ok) return Match(skillId, intent, slots, fuzzy = false, template = re.pattern)
            }
        }
        return null
    }

    private fun matchCode(only: Set<String>?, find: (Skill) -> FastMatch?): Match? {
        for (skill in skills) {
            val hit = find(skill) ?: continue
            if (only != null && hit.intentId !in only) continue
            val intent = skill.intents.firstOrNull { it.id == hit.intentId } ?: continue
            return Match(skill.manifest.id, intent, hit.slots, fuzzy = false, template = "code:${skill.manifest.id}")
        }
        return null
    }

    /** Only what was dictated as such ("nota: …", "ricordami di …"): the one kind of command that may be long. */
    fun matchDictated(utterance: String, lang: Lang): Match? =
        matchCode(null) { it.rawMatch(utterance, lang) } ?: matchRaw(utterance, lang, null)

    /** A long utterance that opens with a command and goes on ([Skill.opener]). */
    fun matchOpener(utterance: String, lang: Lang): Match? {
        val text = Text.stripFillers(Text.normalize(utterance), lang)
        return matchCode(null) { it.opener(text, utterance, lang) }
    }

    /** [only] restricts matching to these intent ids (used while a skill holds the floor). */
    fun match(utterance: String, lang: Lang, only: Set<String>? = null): Match? {
        matchCode(only) { it.rawMatch(utterance, lang)?.takeIf { hit -> !hit.weak } }?.let { return it }
        matchRaw(utterance, lang, only)?.let { return it }
        val text = Text.stripFillers(Text.normalize(utterance), lang)
        if (text.isEmpty()) return null
        matchCode(only) { it.fastMatch(text, lang) }?.let { return it }
        val entries = byLang.getValue(lang.canonical).filter { only == null || it.intent.id in only }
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
        matchCode(only) { it.rawMatch(utterance, lang) }?.let { return it }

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
