package com.pawnai.assistant.skills.phone

import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.PhoneBridgeControl
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.intent

/** Voice control of the phone bridge: pause/resume sharing with pawn-server, per category or all of it. */
class PhoneSkill : Skill {
    override val manifest = SkillManifest(
        id = "phone",
        name = mapOf(Lang.IT to "Condivisione telefono", Lang.EN to "Phone sharing"),
        summary = mapOf(
            Lang.IT to "mettere in pausa o riprendere la condivisione di posizione, notifiche, SMS e chiamate",
            Lang.EN to "pause or resume sharing your location, notifications, texts and calls",
        ),
        cues = mapOf(
            Lang.IT to listOf("condivi*", "posizion*", "localizzazione"),
            Lang.EN to listOf("sharing", "share my", "stop sharing", "my location"),
        ),
    )

    private val category = SlotType.Choice(
        mapOf(
            "call" to listOf("chiamate", "chiamata", "telefonate", "registro chiamate", "calls", "call", "phone calls", "call log"),
            "sms" to listOf("sms", "messaggi", "messaggio", "messaggini", "texts", "text messages", "messages"),
            "notification" to listOf("notifiche", "notifica", "notifications", "notification"),
            "location" to listOf("posizione", "localizzazione", "dove sono", "location", "position", "whereabouts"),
            "status" to listOf("batteria", "stato della batteria", "stato del telefono", "battery", "battery status", "phone status"),
        ),
    )
    private val slotHelp = "What to stop/start sharing; leave empty for all phone sharing"

    // Italian articles/prepositions (normalised: "dell'" → "dell") and possessives before the category.
    private val art = "[il|lo|la|le|i|gli|l] [mia|mie|mio|miei]"
    private val di = "[di|del|dello|della|delle|dei|degli|dell] [mia|mie|mio|miei]"
    private val itStop = "(disattiva|spegni|ferma|interrompi|sospendi|blocca|pausa|metti in pausa|disabilita)"
    private val itStart = "(riprendi|riattiva|attiva|accendi|abilita|avvia|fai ripartire)"
    private val enStop = "(pause|stop|disable|turn off|switch off)"
    private val enStart = "(resume|start|enable|turn on|switch on|restart)"

    override val intents = listOf(
        intent("phone.share.off") {
            description = "Stop sharing phone context (location, texts, calls, notifications, battery) with pawn-server"
            slot("category", category, slotHelp, required = false)
            phrases(
                Lang.IT,
                "(smetti|smettila) di (condividere|mandare|inviare) $art {category}",
                "(smetti|smettila) di condividere [tutto]",
                "non (condividere|mandare|inviare) piu $art {category}",
                "non condividere piu [niente|nulla]",
                "$itStop la condivisione $di {category}",
                "$itStop la condivisione [del telefono]",
            )
            phrases(
                Lang.EN,
                "stop sharing [my|the] {category}",
                "stop sharing [everything|anything]",
                "(don t|do not) share [my|the] {category} [anymore|any more]",
                "$enStop [the] sharing [of] [my|the] {category}",
                "$enStop [the] [phone] sharing",
            )
        },
        intent("phone.share.on") {
            description = "Start or resume sharing phone context (location, texts, calls, notifications, battery) with pawn-server"
            slot("category", category, slotHelp, required = false)
            phrases(
                Lang.IT,
                "(riprendi|ricomincia|torna) a (condividere|mandare|inviare) $art {category}",
                "(riprendi|ricomincia|torna) a condividere",
                "condividi $art {category}",
                "$itStart la condivisione $di {category}",
                "$itStart la condivisione [del telefono]",
            )
            phrases(
                Lang.EN,
                "(start|resume) sharing [my|the] {category} [again]",
                "(start|resume) sharing [again]",
                "share my {category} [again]",
                "$enStart [the] sharing [of] [my|the] {category}",
                "$enStart [the] [phone] sharing",
            )
        },
        intent("phone.share.status") {
            description = "Say what the phone is currently sharing with pawn-server"
            phrases(
                Lang.IT,
                "[che] cosa (stai condividendo|condividi|mandi) [a|al|con|con il] [server|pawn server|pawn]",
                "[qual e|com e] lo stato della condivisione",
                "la condivisione e attiva",
            )
            phrases(
                Lang.EN,
                "what are you sharing", "what do you share", "what (s|is) being shared",
                "[what s|what is] [the] sharing status", "is sharing on",
            )
        },
    )

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val ctl = ctx.services.get<PhoneBridgeControl>()
        val it = ctx.lang == Lang.IT
        if (ctl == null) return SkillResult.say(if (it) "La condivisione del telefono non è disponibile." else "Phone sharing is not available.")
        val cat = call.slot<String>("category")
        val st = ctl.status()
        val notLinked = if (it) "Il telefono non è collegato a pawn-server: apri le impostazioni, nella sezione telefono."
        else "This phone is not linked to pawn-server yet: open the settings, phone section."
        return when (call.intentId) {
            "phone.share.off" -> SkillResult.say(
                when {
                    cat != null -> {
                        ctl.setCategory(cat, false)
                        if (it) "Ok, non condivido più ${itName(cat)}." else "Okay, I've stopped sharing ${enName(cat)}."
                    }
                    !st.enabled -> if (it) "La condivisione è già in pausa." else "Sharing is already paused."
                    else -> {
                        ctl.setEnabled(false)
                        if (it) "Ok, condivisione in pausa: non mando più niente a pawn-server." else "Okay, sharing is paused: nothing leaves the phone."
                    }
                },
            )
            "phone.share.on" -> when {
                !st.registered -> SkillResult.say(notLinked)
                cat != null -> SkillResult.say(
                    when {
                        !ctl.setCategory(cat, true) ->
                            if (it) "Non posso condividere ${itName(cat)} da qui: manca un permesso, apri le impostazioni."
                            else "I can't share ${enName(cat)} from here: a permission is missing, open the settings."
                        !st.enabled ->
                            if (it) "Ok, ${itName(cat)} ${itIsOn(cat)}, ma la condivisione è in pausa: di' \"riprendi la condivisione\"."
                            else "Okay, ${enName(cat)} is on, but sharing is paused: say \"resume sharing\"."
                        else -> if (it) "Ok, condivido ${itName(cat)}." else "Okay, I'm sharing ${enName(cat)}."
                    },
                )
                st.enabled -> SkillResult.say(if (it) "La condivisione è già attiva. ${summary(st.categories, true)}" else "Sharing is already on. ${summary(st.categories, false)}")
                !ctl.setEnabled(true) -> SkillResult.say(notLinked)
                st.categories.isEmpty() -> SkillResult.say(
                    if (it) "Condivisione attiva, ma nessuna categoria è accesa: dimmi cosa condividere, per esempio \"condividi la posizione\"."
                    else "Sharing is on, but no category is: tell me what to share, for example \"share my location\".",
                )
                else -> SkillResult.say(if (it) "Ok, riprendo a condividere. ${summary(st.categories, true)}" else "Okay, sharing resumed. ${summary(st.categories, false)}")
            }
            else -> SkillResult.say(
                when {
                    !st.registered -> if (it) "Non condivido niente: il telefono non è collegato a pawn-server." else "I'm not sharing anything: this phone is not linked to pawn-server."
                    !st.enabled -> if (it) "Non condivido niente: la condivisione è in pausa." else "I'm not sharing anything: sharing is paused."
                    else -> summary(st.categories, it)
                },
            )
        }
    }

    private fun summary(categories: Set<String>, it: Boolean): String {
        val names = PhoneBridgeControl.CATEGORIES.filter { c -> c in categories }.map { c -> if (it) itName(c) else enName(c) }
        if (names.isEmpty()) return if (it) "Non condivido niente: nessuna categoria è attiva." else "I'm not sharing anything: no category is on."
        val list = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + (if (it) " e " else " and ") + names.last()
        return if (it) "Condivido con pawn-server $list." else "I'm sharing $list with pawn-server."
    }

    private fun itIsOn(c: String) = when (c) {
        "location" -> "è attiva"
        "status" -> "è attivo"
        "sms" -> "sono attivi"
        else -> "sono attive"
    }

    private fun itName(c: String) = when (c) {
        "call" -> "le chiamate"
        "sms" -> "gli SMS"
        "notification" -> "le notifiche"
        "location" -> "la posizione"
        "status" -> "lo stato della batteria"
        else -> c
    }

    private fun enName(c: String) = when (c) {
        "call" -> "calls"
        "sms" -> "text messages"
        "notification" -> "notifications"
        "location" -> "your location"
        "status" -> "battery status"
        else -> c
    }
}
