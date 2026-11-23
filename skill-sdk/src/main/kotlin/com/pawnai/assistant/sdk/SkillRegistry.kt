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
    fun manifests(): List<SkillManifest> = skills.map { it.manifest }
}
