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

    /** One-word cues long enough to recognise when misheard: skill id, word, and whether it is a stem. */
    private val soundCues: Map<Lang, List<Triple<String, String, Boolean>>> = Lang.entries.associateWith { lang ->
        skills.flatMap { s ->
            s.manifest.cues[lang].orEmpty().mapNotNull { c ->
                val word = Text.normalize(c.trimEnd().removeSuffix("*"))
                Triple(s.manifest.id, word, c.trimEnd().endsWith("*")).takeIf { ' ' !in word && word.length >= MIN_SOUND_CUE }
            }
        }
    }

    /**
     * The first skill outside [exclude] whose [SkillManifest.cues] [utterance] mentions, or null. After
     * the exact cues, words that only sound like one count ("taimer", "tai mer", "reggistra").
     */
    fun cuedSkill(utterance: String, lang: Lang, exclude: Set<String> = emptySet()): String? {
        val text = Text.normalize(utterance)
        cues.getValue(lang.canonical).firstOrNull { (id, re) -> id !in exclude && re.containsMatchIn(text) }?.let { return it.first }
        val words = text.split(' ')
        val heard = words + words.zipWithNext { a, b -> a + b }
        return soundCues.getValue(lang.canonical).firstOrNull { (id, cue, stem) ->
            id !in exclude && heard.any { w ->
                Text.similarity(w, cue) >= SOUNDS_LIKE ||
                    stem && (cue.length..cue.length + 1).any { n -> w.length > n && Text.similarity(w.take(n), cue) >= SOUNDS_LIKE }
            }
        }?.first
    }

    private companion object {
        const val MIN_SOUND_CUE = 5
        const val SOUNDS_LIKE = 0.8
    }

    fun manifests(): List<SkillManifest> = skills.map { it.manifest }
}
