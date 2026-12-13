package com.pawnai.assistant.skills.language

import com.pawnai.assistant.sdk.Floor
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.sdk.Languages
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.intent

/**
 * "Parla in inglese", "speak French", "parle allemand" lock the assistant's language; "lingua
 * automatica" goes back to following the language the user speaks. The confirmation is spoken in
 * the new language. Port of the Linux assistant's `language.set` (core plugin).
 *
 * The verbs of every language sit in both template sets: a French session matches the English
 * templates ([Lang.canonical]), so "parle en anglais" works there too.
 */
class LanguageSkill : Skill {
    override val manifest = SkillManifest(
        id = "language",
        name = mapOf(Lang.IT to "Lingua", Lang.EN to "Language"),
        summary = mapOf(Lang.IT to "cambiare lingua", Lang.EN to "switch language"),
        cues = mapOf(Lang.IT to listOf("parla in", "parliamo in", "lingua"), Lang.EN to listOf("speak", "talk in", "language")),
    )

    private val language = SlotType.Choice(
        buildMap {
            put(LanguageControl.AUTO, listOf("automatica", "automatico", "automatic", "automatique", "automatisch", "automatico"))
            for (l in Lang.entries) put(l.code, Languages.ALIASES.filterValues { it == l.code }.keys.toList())
        },
    )

    override val intents = listOf(
        intent("language.set") {
            description = "Switch the assistant to a language, or back to automatic language detection"
            exposeToLlm = true
            phrase = false // the confirmation is already in the new language
            slot("language", language, "The language code (it, en, fr, de, es, pt) or auto", required = false)
            examples("parla in tedesco", "speak italian", "lingua automatica")
            val lock = "[$POLITE] ($VERBS) [$PREPS] [l] {language}"
            val auto = listOf(
                "(lingua|language|langue|sprache|idioma) [in] {language}",
                "(rileva|riconosci) [la] lingua [da solo]",
                "detect [the] language [automatically]",
                "(automatic|automatica|auto) (language|lingua|langue)",
            )
            phrases(Lang.IT, lock, *auto.toTypedArray())
            phrases(Lang.EN, lock, *auto.toTypedArray())
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val it = ctx.lang.canonical == Lang.IT
        val control = ctx.services.get<LanguageControl>()
            ?: return SkillResult.say(if (it) "Non posso cambiare lingua qui." else "I can't switch language here.")
        val wanted = call.slot<String>("language") ?: LanguageControl.AUTO
        val allowed = control.allowed()
        if (wanted == LanguageControl.AUTO) {
            if (allowed.size < 2) {
                return say(if (it) "Conosco una sola lingua, non c'è niente da rilevare." else "I only know one language: nothing to detect.")
            }
            control.setMode(LanguageControl.AUTO)
            return say(if (it) "Lingua automatica: rispondo nella lingua in cui mi parli." else "Automatic language: I'll answer in the language you speak.")
        }
        val target = Lang.ofOrNull(wanted)
        if (target == null || target !in allowed || !control.setMode(target.code)) {
            val names = allowed.joinToString(", ") { l -> if (it) l.nativeName else l.englishName }
            return say(if (it) "Non parlo questa lingua. Lingue attive: $names." else "I don't speak that language. Enabled languages: $names.")
        }
        return say(LOCKED.getValue(target))
    }

    private fun say(text: String) = SkillResult(Speech.Text(text), floor = Floor.Keep)

    companion object {
        /** The confirmation, in the language just chosen. */
        val LOCKED = mapOf(
            Lang.IT to "Va bene, parlo italiano.",
            Lang.EN to "Okay, speaking English.",
            Lang.FR to "D'accord, je parle français.",
            Lang.DE to "Okay, ich spreche Deutsch.",
            Lang.ES to "Vale, hablo español.",
            Lang.PT to "Certo, falo português.",
        )

        private const val POLITE = "puoi|potresti|possiamo|can you|could you|let s|lets|please"
        private const val VERBS = "parla|parlami|parlare|parliamo|rispondi|rispondimi|rispondere|passa|passiamo|usa|" +
            "speak|talk|reply|answer|switch|use|parle|parlez|reponds|sprich|antworte|habla|responde"
        private const val PREPS = "in|a|al|all|allo|alla|to me in|to|en|auf|em|en el"
    }
}
