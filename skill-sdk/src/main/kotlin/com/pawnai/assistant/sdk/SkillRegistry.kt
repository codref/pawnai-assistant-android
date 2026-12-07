package com.pawnai.assistant.sdk

/** The set of enabled skills. Validates the ecosystem rules once, at startup. */
class SkillRegistry(skills: List<Skill>) {
    val skills: List<Skill> = skills.toList()
    val matcher: IntentMatcher

    init {
        val ids = mutableSetOf<String>()
        val intentIds = mutableSetOf<String>()
        for (s in skills) {
            val id = s.manifest.id
            require(ids.add(id)) { "Duplicate skill id '$id'" }
            for (i in s.intents) {
                require(i.id.startsWith("$id.")) { "Intent '${i.id}' must be prefixed with its skill id '$id.'" }
                require(intentIds.add(i.id)) { "Duplicate intent id '${i.id}'" }
            }
        }
        matcher = IntentMatcher(this.skills)
    }

    fun skill(id: String): Skill? = skills.firstOrNull { it.manifest.id == id }

    private val cues: Map<Lang, List<Pair<String, Regex>>> = Lang.entries.associateWith { lang ->
        skills.flatMap { s ->
            s.manifest.cues[lang].orEmpty().mapNotNull { c ->
                val stem = c.trimEnd().endsWith("*")
                val words = Text.normalize(c.trimEnd().removeSuffix("*")).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                s.manifest.id to Regex("(^| )" + Regex.escape(words) + if (stem) "" else "( |$)")
            }
        }
    }

    /** The first skill outside [exclude] whose [SkillManifest.cues] [utterance] mentions, or null. */
    fun cuedSkill(utterance: String, lang: Lang, exclude: Set<String> = emptySet()): String? {
        val text = Text.normalize(utterance)
        return cues.getValue(lang.canonical).firstOrNull { (id, re) -> id !in exclude && re.containsMatchIn(text) }?.first
    }
    fun manifests(): List<SkillManifest> = skills.map { it.manifest }
}
