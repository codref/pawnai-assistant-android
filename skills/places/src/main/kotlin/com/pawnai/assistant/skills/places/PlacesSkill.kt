package com.pawnai.assistant.skills.places

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.FastMatch
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.PlaceKind
import com.pawnai.assistant.sdk.PlaceMark
import com.pawnai.assistant.sdk.SensorControl
import com.pawnai.assistant.sdk.SensorException
import com.pawnai.assistant.sdk.SensorException.Reason
import com.pawnai.assistant.sdk.SensorSummary
import com.pawnai.assistant.sdk.StatsRange
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.intent
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Places on the sensor log: "ho parcheggiato qui" / "dove ho parcheggiato?", named places ("ricorda
 * questo posto come palestra"), and the logging switch. Distance and bearing come from the host; this
 * skill only words them.
 */
class PlacesSkill(private val sensors: SensorControl? = null) : Skill {
    override val manifest = SkillManifest(
        id = "places",
        name = mapOf(Lang.IT to "Luoghi", Lang.EN to "Places"),
        summary = mapOf(Lang.IT to "ricordare dove hai parcheggiato", Lang.EN to "remember where you parked"),
        cues = mapOf(
            Lang.IT to listOf("parcheggi*", "la macchina", "l auto", "quanti passi", "ho camminato", "questo posto", "ho segnato", "spostamenti"),
            Lang.EN to listOf("parked", "parking", "the car", "my car", "steps", "this place", "this spot", "my movements"),
        ),
    )

    override val intents = listOf(
        intent("places.park") {
            description = "The user has just parked and wants the car's position remembered"
            phrase = false // addresses and "no fix" must be said as written
            phrases(
                Lang.IT,
                "ho parcheggiato [qui|qua]", "ho lasciato la (macchina|auto|moto) [qui|qua]",
                "(ricorda|ricordati|segna|memorizza|salva) dove ho parcheggiato",
                "(ricorda|ricordati|segna|memorizza|salva) [la] (posizione|il parcheggio) [della] [macchina|auto|moto]",
            )
            phrases(
                Lang.EN,
                "i parked [here]", "i left the car here", "(remember|save|mark) where i parked",
                "(remember|save|mark) [my] parking [spot]", "(remember|save|mark) where the car is",
            )
        },
        intent("places.find_car") {
            description = "The user asks where they parked / where the car is"
            phrase = false
            phrases(
                Lang.IT,
                "[ricordami|dimmi] dove ho parcheggiato", "[ricordami|dimmi] dove ho lasciato la (macchina|auto|moto)",
                "dov'e la [mia] (macchina|auto|moto)", "dove si trova la [mia] (macchina|auto|moto)",
                "dove sta la [mia] (macchina|auto|moto)", "portami alla [mia] (macchina|auto|moto)",
            )
            phrases(Lang.EN, "where did i park", "(remind|tell) me where i parked", "where is my car", "where's my car", "where did i leave the car", "take me to my car")
        },
        intent("places.mark") {
            description = "The user wants the current position remembered as a named place"
            phrase = false
            slot("label", SlotType.FreeText(maxLength = 40), "The place name, e.g. palestra", ask = "Come lo chiamo?" to "What should I call it?")
            examples("ricorda questo posto come ufficio", "save this spot as gym")
            phrases(Lang.IT, "(ricorda|ricordati|segna|memorizza|salva) questo (posto|luogo) come {label}", "chiama questo posto {label}")
            phrases(Lang.EN, "(remember|save|mark) this (place|spot) as {label}", "call this place {label}")
        },
        intent("places.find") {
            description = "The user asks where a place they marked by name is"
            phrase = false
            slot("label", SlotType.FreeText(maxLength = 40), "The place name the user marked", ask = "Quale posto?" to "Which place?")
            examples("dove ho segnato ufficio", "where did i mark gym")
            phrases(Lang.IT, "dove ho segnato {label}", "quanto dista il posto {label}")
            phrases(Lang.EN, "where did i mark {label}", "how far is the place {label}")
        },
        intent("places.stats") {
            examples("quanti passi ho fatto ieri", "how much did i walk today")
            description = "The user asks how much they walked / travelled / how many steps, today or over a period"
            phrase = false
            slot("range", RANGE, "today | yesterday | week | month", required = false)
            phrases(
                Lang.IT,
                "quanto ho camminato [{range}]", "quanti passi ho fatto [{range}]", "quanta strada ho fatto [{range}]",
                "quanti (chilometri|km) ho fatto [{range}]", "quanto mi sono mosso [{range}]",
                "(statistiche|riepilogo) [dei] [miei] (spostamenti|movimenti) [{range}]",
            )
            phrases(
                Lang.EN,
                "how much did i walk [{range}]", "how many steps [did i take|have i taken|i took] [{range}]",
                "how far did i (walk|go|travel) [{range}]", "(stats|summary) [of] my (movements|activity) [{range}]",
            )
        },
        intent("places.top") {
            examples("dove sono stato ieri", "where have i been today")
            description = "The user asks where they spent most of their time, today or over a period"
            phrase = false
            slot("range", RANGE, "today | yesterday | week | month", required = false)
            phrases(
                Lang.IT,
                "dove ho passato [il] (più|piu) tempo [{range}]", "dove sono stato [di piu|di più] [{range}]",
                "quali (posti|luoghi) ho frequentato [di piu|di più] [{range}]",
            )
            phrases(Lang.EN, "where did i spend [the] most [of my] time [{range}]", "where have i been [{range}]", "which places did i go to [{range}]")
        },
        intent("places.tracking") {
            description = "The user turns sensor / location logging on or off"
            slot("action", SlotType.FreeText(maxLength = 10), "on | off", required = false)
            phrase = false
            phrases(Lang.IT, "registra i sensori", "traccia i miei spostamenti")
            phrases(Lang.EN, "track my movements")
        },
    )

    override fun fastMatch(text: String, lang: Lang): FastMatch? {
        TRACKING_RE.matchEntire(text)?.let { m ->
            return FastMatch("places.tracking", mapOf("action" to if (m.groupValues[1] in OFF_VERBS) "off" else "on"))
        }
        return null
    }

    private fun sensors(ctx: SkillContext) = ctx.services.get<SensorControl>() ?: sensors

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val s = sensors(ctx) ?: return SkillResult.say(ctx.t("Qui non ho accesso alla posizione.", "I have no access to location here."))
        return try {
            run(call, ctx, s)
        } catch (e: SensorException) {
            SkillResult.say(fail(e, ctx))
        }
    }

    private suspend fun run(call: Invocation, ctx: SkillContext, s: SensorControl): SkillResult = when (call.intentId) {
        "places.park" -> {
            val m = s.mark(PlaceKind.PARKING)
            SkillResult.say(
                m.address?.let { ctx.t("Segnato: hai parcheggiato in $it.", "Got it: you parked at $it.") }
                    ?: ctx.t("Segnato il parcheggio${precision(m, ctx)}.", "Parking spot saved${precision(m, ctx)}."),
            )
        }
        "places.mark" -> {
            val label = call.slot<String>("label")?.trim().orEmpty()
            if (label.isEmpty()) SkillResult.say(ctx.t("Come chiamo questo posto?", "What should I call this place?")) else {
                val m = s.mark(PlaceKind.PLACE, label)
                SkillResult.say(
                    m.address?.let { ctx.t("Ricorderò $label: $it.", "I'll remember $label: $it.") }
                        ?: ctx.t("Ricorderò questo posto come $label.", "I'll remember this place as $label."),
                )
            }
        }
        "places.find_car" -> {
            val m = s.lastMark(PlaceKind.PARKING)
                ?: return SkillResult.say(
                    ctx.t("Non ho segnato nessun parcheggio. Quando lasci la macchina dimmi \"ho parcheggiato qui\".",
                        "I have no parking spot saved. When you leave the car, tell me \"I parked here\"."),
                )
            val left = if (m.auto) ctx.t("Ho rilevato il parcheggio", "I detected the parking") else ctx.t("L'hai lasciata", "You left it")
            where(m, ctx.t("La macchina", "The car"), left, ctx, s)
        }
        "places.find" -> {
            val label = call.slot<String>("label")?.trim().orEmpty()
            val m = s.lastMark(PlaceKind.PLACE, label)
                ?: return SkillResult.say(ctx.t("Non ho nessun posto chiamato $label.", "I have no place called $label."))
            where(m, m.label ?: label, ctx.t("L'hai segnato", "You marked it"), ctx, s)
        }
        "places.stats", "places.top" -> {
            val range = call.slot<String>("range")?.let { r -> StatsRange.entries.firstOrNull { it.name.equals(r, true) } } ?: StatsRange.TODAY
            val sum = s.summary(range)
            when {
                sum == null -> SkillResult.say(ctx.t("Qui non ho il registro dei sensori.", "I have no sensor log here."))
                sum.samples == 0 -> SkillResult.say(
                    if (s.enabled) ctx.t("Non ho ancora dati per ${rangeWord(range, true).lowercase()}.", "I have no data yet for ${rangeWord(range, false).lowercase()}.")
                    else ctx.t("Non ho dati: la registrazione dei sensori è spenta. Dimmi \"attiva il tracciamento\".",
                        "I have no data: sensor logging is off. Say \"enable sensor logging\"."),
                )
                call.intentId == "places.stats" -> stats(sum, ctx)
                else -> top(sum, ctx)
            }
        }
        "places.tracking" -> {
            val on = call.slot<String>("action")?.trim()?.lowercase() !in OFF_WORDS
            s.setEnabled(on)
            SkillResult.say(
                if (on) ctx.t("Registrazione dei sensori attiva: tengo traccia di posizione e movimento.", "Sensor logging on: I'm keeping track of location and movement.")
                else ctx.t("Registrazione dei sensori spenta.", "Sensor logging off."),
            )
        }
        else -> SkillResult.Silent
    }

    /** "La macchina è a 350 metri verso nord-est, in Via Roma 12. L'hai lasciata 2 ore fa." */
    private suspend fun where(m: PlaceMark, subject: String, leftVerb: String, ctx: SkillContext, s: SensorControl): SkillResult {
        val rel = s.relative(m)
        val it = ctx.lang.canonical == Lang.IT
        val at = m.address?.let { a -> if (it) ", in $a" else ", at $a" }.orEmpty()
        val d = rel.distanceM
        val dir = rel.bearingDeg?.let { b -> compass(b, it) }
        val position = when {
            d == null -> m.address?.let { a -> if (it) "$subject è in $a" else "$subject is at $a" }
            d < NEAR_M -> if (it) "$subject è qui vicino, a meno di ${NEAR_M.toInt()} metri$at" else "$subject is right here, within ${NEAR_M.toInt()} metres$at"
            it -> "$subject è a ${distance(d, true)}${dir?.let { w -> " verso $w" }.orEmpty()}$at"
            else -> "$subject is ${distance(d, false)}${dir?.let { w -> " $w" }.orEmpty()}$at"
        }
        val ago = ago(ctx.clock.millis() - m.atMillis, it)
        val text = position?.let { p -> "$p. $leftVerb $ago." }
            ?: ctx.t("Non so dove sei adesso, ma ti mando la posizione sul telefono. $leftVerb $ago.",
                "I can't tell where you are now, but I'm sending the spot to your phone. $leftVerb $ago.")
        s.reveal(m)
        val title = if (m.kind == PlaceKind.PARKING) ctx.t("Parcheggio", "Parking") else (m.label ?: subject)
        val body = listOfNotNull(m.address, "%.5f, %.5f".format(Locale.ROOT, m.lat, m.lon), d?.let { distance(it, ctx.lang.canonical == Lang.IT) }).joinToString(" · ") +
            "\n\n" + mapFence(m.lat, m.lon, title, if (m.kind == PlaceKind.PARKING) "parking" else "place")
        return SkillResult.say(text, Card.Message(title, body))
    }

    /** A one-point `pawn-block` map (the same fence pawn-server answers carry), drawn by the chat card. */
    private fun mapFence(lat: Double, lon: Double, label: String, kind: String): String {
        val esc = label.replace("\\", "\\\\").replace("\"", "\\\"")
        return "```pawn-block\n" +
            "{\"type\":\"map\",\"points\":[{\"lat\":%.6f,\"lon\":%.6f,\"label\":\"%s\",\"kind\":\"%s\"}]}".format(Locale.ROOT, lat, lon, esc, kind) +
            "\n```"
    }

    /** "Oggi hai percorso 3,1 chilometri e fatto 5240 passi. A piedi 42 minuti, in auto 20 minuti." */
    private fun stats(sum: SensorSummary, ctx: SkillContext): SkillResult {
        val it = ctx.lang.canonical == Lang.IT
        val head = rangeWord(sum.range, it)
        val walked = if (it) "$head hai percorso ${distance(sum.distanceM, true)}" else "$head you travelled ${distance(sum.distanceM, false)}"
        val steps = sum.steps?.let { n -> if (it) " e fatto $n passi" else " and took $n steps" }.orEmpty()
        val modes = listOfNotNull(
            sum.walkingMs.takeIf { m -> m >= 60_000 }?.let { m -> if (it) "a piedi ${duration(m, true)}" else "${duration(m, false)} on foot" },
            sum.vehicleMs.takeIf { m -> m >= 60_000 }?.let { m -> if (it) "in auto ${duration(m, true)}" else "${duration(m, false)} in a vehicle" },
        )
        val tail = if (modes.isEmpty()) "" else " " + modes.joinToString(", ").replaceFirstChar { c -> c.uppercase() } + "."
        val body = listOfNotNull(
            distance(sum.distanceM, it),
            sum.steps?.let { n -> if (it) "$n passi" else "$n steps" },
            if (it) "a piedi ${duration(sum.walkingMs, true)}" else "on foot ${duration(sum.walkingMs, false)}",
            if (it) "in veicolo ${duration(sum.vehicleMs, true)}" else "in a vehicle ${duration(sum.vehicleMs, false)}",
        ).joinToString(" · ")
        return SkillResult.say("$walked$steps.$tail", Card.Message(head, body))
    }

    /** "Il posto dove hai passato più tempo oggi è casa: 9 ore. Poi Via Dante 3: 2 ore in 2 visite." */
    private fun top(sum: SensorSummary, ctx: SkillContext): SkillResult {
        val it = ctx.lang.canonical == Lang.IT
        val places = sum.places.take(3)
        if (places.isEmpty()) return SkillResult.say(
            ctx.t("${rangeWord(sum.range, true)} non ti sei fermato a lungo in nessun posto.", "${rangeWord(sum.range, false)} you didn't stay long anywhere."),
        )
        fun name(p: com.pawnai.assistant.sdk.PlaceStat) = when {
            p.home -> if (it) "casa" else "home"
            p.name != null -> p.name
            p.address != null -> p.address
            else -> if (it) "un posto senza nome" else "an unnamed place"
        }
        fun detail(p: com.pawnai.assistant.sdk.PlaceStat) = duration(p.dwellMs, it) +
            if (p.visits > 1) (if (it) " in ${p.visits} visite" else " over ${p.visits} visits") else ""
        val first = places.first()
        val head = if (it) "Il posto dove hai passato più tempo ${rangeWord(sum.range, true).lowercase()} è ${name(first)}: ${detail(first)}."
        else "${rangeWord(sum.range, false)}, you spent the most time at ${name(first)}: ${detail(first)}."
        val rest = places.drop(1).joinToString(" ") { p -> if (it) "Poi ${name(p)}: ${detail(p)}." else "Then ${name(p)}: ${detail(p)}." }
        val body = places.mapIndexed { i, p -> "${i + 1}. ${name(p)} · ${detail(p)}" }.joinToString("\n")
        return SkillResult.say(listOf(head, rest).filter { s -> s.isNotEmpty() }.joinToString(" "), Card.Message(ctx.t("Dove passi il tempo", "Where your time goes"), body))
    }

    private fun precision(m: PlaceMark, ctx: SkillContext): String {
        val acc = m.accuracyM?.roundToInt() ?: return ""
        return if (acc <= 25) "" else ctx.t(" (precisione di circa $acc metri)", " (accurate to about $acc metres)")
    }

    private fun fail(e: SensorException, ctx: SkillContext): String = when (e.reason) {
        Reason.NO_PERMISSION -> ctx.t("Non ho il permesso di usare la posizione: attivalo nelle impostazioni dei sensori.",
            "I don't have location permission: turn it on in the sensor settings.")
        Reason.NO_FIX -> ctx.t("Non riesco a trovare la posizione adesso. Riprova all'aperto.", "I can't get a location fix right now. Try again outdoors.")
        Reason.NOT_STARTED -> ctx.t("Non riesco ad avviare la registrazione: apri l'app e riprova.", "I can't start logging: open the app and try again.")
        Reason.FAILED -> ctx.t("I sensori dicono: ${e.message}.", "The sensors say: ${e.message}.")
    }

    companion object {
        private const val NEAR_M = 30.0

        private val RANGE = SlotType.Choice(
            mapOf(
                "today" to listOf("oggi", "today", "di oggi"),
                "yesterday" to listOf("ieri", "yesterday", "di ieri"),
                "week" to listOf("questa settimana", "in settimana", "la settimana", "nell'ultima settimana", "negli ultimi sette giorni",
                    "this week", "last week", "the last week", "in the last week", "in the past week"),
                "month" to listOf("questo mese", "nel mese", "nell'ultimo mese", "this month", "last month", "in the last month", "in the past month"),
            ),
        )

        fun rangeWord(r: StatsRange, it: Boolean): String = when (r) {
            StatsRange.TODAY -> if (it) "Oggi" else "Today"
            StatsRange.YESTERDAY -> if (it) "Ieri" else "Yesterday"
            StatsRange.WEEK -> if (it) "Negli ultimi 7 giorni" else "In the last 7 days"
            StatsRange.MONTH -> if (it) "Negli ultimi 30 giorni" else "In the last 30 days"
        }

        /** "42 minuti", "un'ora e 5 minuti", "9 ore"; "42 minutes", "1 hour 5 minutes". */
        fun duration(ms: Long, it: Boolean): String {
            val min = (ms / 60_000).coerceAtLeast(0)
            val h = min / 60
            val m = min % 60
            if (h == 0L) return if (it) (if (m == 1L) "un minuto" else "$m minuti") else (if (m == 1L) "1 minute" else "$m minutes")
            val hs = if (it) (if (h == 1L) "un'ora" else "$h ore") else (if (h == 1L) "1 hour" else "$h hours")
            if (h >= 10 || m == 0L) return hs
            return if (it) "$hs e $m minuti" else "$hs $m minutes"
        }

        // "attiva / disattiva il tracciamento", "enable / disable sensor logging"
        private val TRACKING_RE = Regex(
            "^(attiva|disattiva|accendi|spegni|avvia|ferma|enable|disable|turn on|turn off|start|stop)" +
                " (?:il |la |i |the )?(?:tracciamento|tracciamento della posizione|registrazione dei sensori|sensori" +
                "|sensor logging|sensor recording|location tracking|location logging)$",
        )
        private val OFF_VERBS = setOf("disattiva", "spegni", "ferma", "disable", "turn off", "stop")
        private val OFF_WORDS = setOf("off", "disable", "disattiva", "spegni", "ferma", "stop", "false", "no")

        private val COMPASS_IT = listOf("nord", "nord-est", "est", "sud-est", "sud", "sud-ovest", "ovest", "nord-ovest")
        private val COMPASS_EN = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

        fun compass(bearingDeg: Double, it: Boolean): String {
            val i = (((bearingDeg % 360 + 360) % 360 + 22.5) / 45.0).toInt() % 8
            return (if (it) COMPASS_IT else COMPASS_EN)[i]
        }

        /** "350 metri" / "1,2 chilometri"; "350 metres" / "1.2 kilometres". */
        fun distance(m: Double, it: Boolean): String = if (m < 1000) {
            val r = ((m / 10).roundToLong() * 10).coerceAtLeast(10)
            if (it) "$r metri" else "$r metres"
        } else {
            val km = (m / 100).roundToLong() / 10.0
            val s = if (km % 1.0 == 0.0) km.toLong().toString() else if (it) km.toString().replace('.', ',') else km.toString()
            if (it) (if (s == "1") "un chilometro" else "$s chilometri") else (if (s == "1") "one kilometre" else "$s kilometres")
        }

        /** "2 ore fa", "pochi minuti fa", "ieri"… */
        fun ago(ms: Long, it: Boolean): String {
            val min = (ms / 60_000).coerceAtLeast(0)
            val h = min / 60
            val d = h / 24
            return when {
                min < 2 -> if (it) "poco fa" else "just now"
                min < 60 -> if (it) "$min minuti fa" else "$min minutes ago"
                h == 1L -> if (it) "un'ora fa" else "an hour ago"
                h < 24 -> if (it) "$h ore fa" else "$h hours ago"
                d == 1L -> if (it) "ieri" else "yesterday"
                else -> if (it) "$d giorni fa" else "$d days ago"
            }
        }
    }
}

internal fun SkillContext.t(it: String, en: String) = if (lang.canonical == Lang.IT) it else en
