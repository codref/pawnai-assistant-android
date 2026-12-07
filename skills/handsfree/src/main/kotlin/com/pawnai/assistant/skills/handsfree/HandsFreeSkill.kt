package com.pawnai.assistant.skills.handsfree

import com.pawnai.assistant.sdk.HandsFreeControl
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.sdk.intent

/** Voice control of hands-free listening ("hey pawn"). */
class HandsFreeSkill : Skill {
    override val manifest = SkillManifest(
        id = "handsfree",
        name = mapOf(Lang.IT to "Mani libere", Lang.EN to "Hands-free"),
        summary = mapOf(Lang.IT to "attivare o spegnere l'ascolto a mani libere", Lang.EN to "turn hands-free listening on or off"),
        cues = mapOf(
            Lang.IT to listOf("mani libere", "hands free", "parola di attivazione", "ascolto continuo"),
            Lang.EN to listOf("hands free", "handsfree", "wake word"),
        ),
    )

    private val itMode = "[la] [modalita] (mani libere|hands free|ascolto continuo|parola di attivazione)"
    private val enMode = "[the] (hands free|wake word|always on listening) [mode]"

    override val intents = listOf(
        intent("handsfree.off") {
            description = "Turn off hands-free listening for the wake word"
            phrases(
                Lang.IT,
                "(disattiva|spegni|togli|disabilita|ferma|chiudi) $itMode",
                "smetti di (ascoltare|ascoltarmi)", "non (ascoltare|ascoltarmi) piu", "basta ascoltare",
            )
            phrases(Lang.EN, "(turn off|disable|stop|switch off) $enMode", "stop listening [to me]", "don t listen anymore")
        },
        intent("handsfree.on") {
            description = "Turn on hands-free listening for the wake word"
            phrases(Lang.IT, "(attiva|accendi|abilita|riattiva) $itMode", "ascoltami sempre")
            phrases(Lang.EN, "(turn on|enable|start|switch on) $enMode", "always listen")
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val ctl = ctx.services.get<HandsFreeControl>()
        val it = ctx.lang == Lang.IT
        if (ctl == null) return SkillResult.say(if (it) "Le mani libere non sono disponibili." else "Hands-free is not available.")
        return when (call.intentId) {
            "handsfree.off" -> {
                val was = ctl.isOn()
                ctl.set(false)
                val text = when {
                    !was && it -> "Le mani libere sono già spente."
                    !was -> "Hands-free is already off."
                    it -> "Ok, smetto di ascoltare. Per riattivarle apri l'app o usa il riquadro."
                    else -> "Okay, I'll stop listening. Open the app or use the tile to turn it back on."
                }
                SkillResult(Speech.Text(text), endSession = true)
            }
            else -> {
                if (ctl.isOn()) return SkillResult.say(if (it) "Ti sto già ascoltando: di' \"hey pawn\"." else "I'm already listening: say \"hey pawn\".")
                if (ctl.set(true)) SkillResult(Speech.Text(if (it) "Mani libere attive: di' \"hey pawn\" quando vuoi." else "Hands-free is on: say \"hey pawn\" any time."), endSession = true)
                else SkillResult.say(if (it) "Non posso attivarle da qui: apri l'app e tocca mani libere." else "I can't turn it on from here: open the app and tap hands-free.")
            }
        }
    }
}
