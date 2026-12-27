package com.pawnai.assistant.skills.timer

import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Durations
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SlotType
import com.pawnai.assistant.sdk.TimerInfo
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.sdk.intent

/** App-owned countdown timers: set, status, pause/resume, add time, cancel, named, dismiss. */
class TimerSkill : Skill {
    override val manifest = SkillManifest(
        id = "timer",
        name = mapOf(Lang.IT to "Timer", Lang.EN to "Timer"),
        summary = mapOf(
            Lang.IT to "impostare, controllare e fermare timer",
            Lang.EN to "set, check and control timers",
        ),
        cues = mapOf(
            Lang.IT to listOf("timer", "sveglia", "svegliami", "countdown", "conto alla rovescia", "cronometro",
                "avvisami tra", "avvisami fra", "avvisami dopo", "ricordami tra", "ricordami fra"),
            Lang.EN to listOf("timer*", "alarm", "countdown", "count down", "wake me", "remind me in", "stopwatch"),
        ),
    )

    private val duration = SlotType.Duration(MAX_SECONDS)
    private val nameSlot = SlotType.FreeText(40)

    override val intents = listOf(
        intent("timer.set") {
            description = "Start a countdown timer, optionally with a short name"
            slot("duration", duration, "How long the timer runs", ask = "Per quanto tempo?" to "For how long?")
            examples("metti un timer di dieci minuti", "timer pasta otto minuti", "wake me in half an hour")
            slot("name", nameSlot, "Optional short name (e.g. pasta, oven)", required = false)
            phrases(
                Lang.IT,
                "(metti|imposta|avvia|fai partire|mettimi|impostami) [un] timer [di|da|per] {duration}",
                "(metti|imposta|avvia|fai partire) [un] timer {name} [di|da|per] {duration}",
                "timer [di|da|per] {duration}",
                "timer {name} [di|da|per] {duration}",
                "(fammi|mi fai) un timer [di|da] {duration}",
                "(avvisami|chiamami|svegliami|ricordami) (tra|fra) {duration}",
                "un timer di {duration}",
            )
            phrases(
                Lang.EN,
                "(set|start) [a|the] timer (for|of) {duration}",
                "(set|start) [a|the] {name} timer (for|of) {duration}",
                "[set|start] [a|an] {duration} timer",
                "[set|start] [a|an] {duration} {name} timer",
                "timer [for] {duration}",
                "(remind|wake|call|alert) me in {duration}",
            )
        },
        intent("timer.status") {
            description = "Say how much time is left on one or all timers"
            slot("name", nameSlot, "Optional timer name", required = false)
            phrases(
                Lang.IT,
                "(quanto manca|quanto tempo manca|che tempo rimane) [al|sul|del|sul] [timer]",
                "(quanto manca|quanto tempo manca) [al|sul|del] timer {name}",
                "(stato|stato del) timer",
                "timer attivi",
                "lista [dei] timer",
            )
            phrases(
                Lang.EN,
                "how much time (is left|left|remaining) [on|for] [the] [timer]",
                "how much time (is left|left|remaining) [on|for] [the] {name} [timer]",
                "(timer|timers) status",
                "what timers (are|do i have) [running|active]",
                "list [my|the] timers",
            )
        },
        intent("timer.cancel") {
            description = "Cancel a countdown timer"
            slot("name", nameSlot, "Optional timer name", required = false)
            phrases(
                Lang.IT,
                "(cancella|annulla|elimina|ferma|spegni|togli) [il] timer",
                "(cancella|annulla|elimina|ferma|spegni|togli) [il] timer {name}",
                "stoppa [il] timer",
                "stoppa [il] timer {name}",
            )
            phrases(
                Lang.EN,
                "(cancel|delete|stop|kill) [the|my] timer",
                "(cancel|delete|stop|kill) [the|my] {name} timer",
                "(cancel|delete|stop|kill) [the|my] timer {name}",
            )
        },
        intent("timer.pause") {
            description = "Pause a running countdown timer"
            slot("name", nameSlot, "Optional timer name", required = false)
            phrases(
                Lang.IT,
                "(metti in pausa|metti pausa|pausa) [il] timer",
                "(metti in pausa|metti pausa|pausa) [il] timer {name}",
                "sospendi [il] timer",
                "sospendi [il] timer {name}",
            )
            phrases(
                Lang.EN,
                "pause [the|my] timer",
                "pause [the|my] {name} timer",
                "pause [the|my] timer {name}",
            )
        },
        intent("timer.resume") {
            description = "Resume a paused countdown timer"
            slot("name", nameSlot, "Optional timer name", required = false)
            phrases(
                Lang.IT,
                "(riprendi|riavvia|continua) [il] timer",
                "(riprendi|riavvia|continua) [il] timer {name}",
                "togli [la] pausa [dal|del] timer",
            )
            phrases(
                Lang.EN,
                "(resume|unpause|continue) [the|my] timer",
                "(resume|unpause|continue) [the|my] {name} timer",
                "(resume|unpause|continue) [the|my] timer {name}",
            )
        },
        intent("timer.add") {
            description = "Add time to a running or paused timer"
            slot("duration", duration, "How much time to add", ask = "Quanto tempo aggiungo?" to "How much time should I add?")
            examples("aggiungi cinque minuti al timer", "add a minute to the timer")
            slot("name", nameSlot, "Optional timer name", required = false)
            phrases(
                Lang.IT,
                "(aggiungi|allunga|metti ancora) {duration} (al|sul|del) timer",
                "(aggiungi|allunga|metti ancora) {duration} (al|sul|del) timer {name}",
                "aggiungi {duration} al {name}",
            )
            phrases(
                Lang.EN,
                "(add|give) [me] {duration} (to|on) [the|my] timer",
                "(add|give) [me] {duration} (to|on) [the|my] {name} timer",
                "add {duration} to [the] {name} timer",
            )
        },
        intent("timer.dismiss") {
            description = "Silence a ringing timer alarm"
            slot("name", nameSlot, "Optional timer name", required = false)
            phrases(
                Lang.IT,
                "(silenzia|spegni) [il|l|la|lo] (allarme|timer|sveglia)",
                "(silenzia|spegni) [il|l] timer {name}",
                "ho sentito [il timer]",
            )
            phrases(
                Lang.EN,
                "(dismiss|silence) [the] (alarm|timer)",
                "(dismiss|silence|stop) [the] {name} (timer|alarm)",
                "i heard (it|the timer|the alarm)",
            )
        },
    )

    override fun situation(ctx: SkillContext): String? {
        val timers = ctx.services.get<TimerService>()?.list().orEmpty()
        return when {
            timers.isEmpty() -> null
            timers.any { it.ringing } -> "a timer is ringing"
            timers.all { it.paused } -> "a timer is paused"
            else -> if (timers.size == 1) "a timer is running" else "${timers.size} timers are running"
        }
    }

    override suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult {
        val service = ctx.services.get<TimerService>()
            ?: return SkillResult.say(if (ctx.lang == Lang.IT) "Timer non disponibile." else "Timers are unavailable.")
        return when (call.intentId) {
            "timer.set" -> set(call, ctx, service)
            "timer.status" -> status(call, ctx, service)
            "timer.cancel" -> cancelNamed(call, ctx, service)
            "timer.pause" -> pause(call, ctx, service)
            "timer.resume" -> resume(call, ctx, service)
            "timer.add" -> add(call, ctx, service)
            "timer.dismiss" -> dismiss(call, ctx, service)
            else -> SkillResult.say(if (ctx.lang == Lang.IT) "Non so gestire questo comando." else "I don't know that timer command.")
        }
    }

    override suspend fun cancel(ctx: SkillContext): SkillResult? {
        val service = ctx.services.get<TimerService>() ?: return null
        val ringing = service.list().filter { it.ringing }
        if (ringing.isNotEmpty()) {
            val t = if (ringing.size == 1) service.dismiss(ringing[0].id) else null
            return when {
                t != null -> SkillResult.say(if (ctx.lang == Lang.IT) "Ok, timer spento." else "Okay, timer silenced.")
                else -> SkillResult.say(
                    if (ctx.lang == Lang.IT) "Quale timer vuoi spegnere? ${namesList(ringing, ctx.lang)}"
                    else "Which timer should I silence? ${namesList(ringing, ctx.lang)}",
                )
            }
        }
        val active = service.list().filter { !it.ringing }
        if (active.size == 1) {
            val t = service.cancel(active[0].id) ?: return null
            return SkillResult.say(
                if (ctx.lang == Lang.IT) "Timer ${t.label} cancellato." else "${t.label} cancelled.",
            )
        }
        return null
    }

    private suspend fun set(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val seconds = call.require<Int>("duration")
        val name = call.slot<String>("name")?.trim()?.takeIf { it.isNotEmpty() }
        val spoken = Durations.speak(seconds, ctx.lang)
        val display = when {
            name != null -> name
            ctx.lang == Lang.IT -> "Timer di $spoken"
            else -> "$spoken timer"
        }
        val t = service.start(seconds, name, display)
        if (t == null) {
            return SkillResult.say(
                if (ctx.lang == Lang.IT) "Non riesco a impostare il timer." else "I couldn't set the timer.",
            )
        }
        val card = Card.Countdown(t.id, t.label, seconds, t.startedAtMillis)
        val speech = when {
            name != null && ctx.lang == Lang.IT -> "Timer $name di $spoken avviato."
            name != null -> "$name timer set for $spoken."
            ctx.lang == Lang.IT -> "Timer di $spoken avviato."
            else -> "Timer set for $spoken."
        }
        return SkillResult.say(speech, card)
    }

    private fun status(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val name = call.slot<String>("name")
        val all = service.list()
        if (all.isEmpty()) {
            return SkillResult.say(if (ctx.lang == Lang.IT) "Nessun timer attivo." else "No timers are running.")
        }
        if (name != null) {
            val t = service.find(name)
                ?: return SkillResult.say(
                    if (ctx.lang == Lang.IT) "Non trovo il timer $name." else "I can't find a timer named $name.",
                )
            return SkillResult.say(statusLine(t, ctx.lang), cardFor(t))
        }
        if (all.size == 1) {
            val t = all[0]
            return SkillResult.say(statusLine(t, ctx.lang), cardFor(t))
        }
        val lines = all.joinToString(if (ctx.lang == Lang.IT) "; " else "; ") { statusLine(it, ctx.lang) }
        return SkillResult.say(
            if (ctx.lang == Lang.IT) "Hai ${all.size} timer: $lines" else "You have ${all.size} timers: $lines",
        )
    }

    private suspend fun cancelNamed(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val name = call.slot<String>("name")
        val t = mutate(service, name) { service.cancel(it) }
            ?: return noneOrAsk(ctx, service, name, "cancellare", "cancel")
        return SkillResult.say(
            if (ctx.lang == Lang.IT) "Timer ${t.label} cancellato." else "${t.label} cancelled.",
        )
    }

    private suspend fun pause(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val name = call.slot<String>("name")
        val t = mutate(service, name) { service.pause(it) }
            ?: return noneOrAsk(ctx, service, name, "mettere in pausa", "pause")
        return SkillResult.say(
            if (ctx.lang == Lang.IT) "Timer ${t.label} in pausa." else "${t.label} paused.",
            cardFor(t),
        )
    }

    private suspend fun resume(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val name = call.slot<String>("name")
        val t = mutate(service, name) { service.resume(it) }
            ?: return noneOrAsk(ctx, service, name, "riprendere", "resume")
        return SkillResult.say(
            if (ctx.lang == Lang.IT) "Timer ${t.label} ripreso." else "${t.label} resumed.",
            cardFor(t),
        )
    }

    private suspend fun add(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val seconds = call.require<Int>("duration")
        val name = call.slot<String>("name")
        val spoken = Durations.speak(seconds, ctx.lang)
        val t = mutate(service, name) { service.add(seconds, it) }
            ?: return noneOrAsk(ctx, service, name, "allungare", "extend")
        val left = Durations.speak(t.remainingSeconds, ctx.lang)
        return SkillResult.say(
            if (ctx.lang == Lang.IT) "Aggiunti $spoken a ${t.label}. Rimangono $left."
            else "Added $spoken to ${t.label}. $left left.",
            cardFor(t),
        )
    }

    private suspend fun dismiss(call: Invocation, ctx: SkillContext, service: TimerService): SkillResult {
        val name = call.slot<String>("name")
        val ringing = service.list().filter { it.ringing }
        if (ringing.isEmpty()) {
            return SkillResult.say(if (ctx.lang == Lang.IT) "Nessun timer sta suonando." else "No timer is ringing.")
        }
        val t = when {
            name != null -> service.dismiss(name)
            ringing.size == 1 -> service.dismiss(ringing[0].id)
            else -> null
        }
        return when {
            t != null -> SkillResult.say(if (ctx.lang == Lang.IT) "Ok, timer spento." else "Okay, timer silenced.")
            name != null -> SkillResult.say(
                if (ctx.lang == Lang.IT) "Non trovo il timer $name che sta suonando."
                else "I can't find a ringing timer named $name.",
            )
            else -> SkillResult.say(
                if (ctx.lang == Lang.IT) "Quale timer vuoi spegnere? ${namesList(ringing, ctx.lang)}"
                else "Which timer should I silence? ${namesList(ringing, ctx.lang)}",
            )
        }
    }

    private suspend fun mutate(
        service: TimerService,
        name: String?,
        action: suspend (String?) -> TimerInfo?,
    ): TimerInfo? {
        val target = service.find(name) ?: return null
        return action(target.id)
    }

    private fun noneOrAsk(
        ctx: SkillContext,
        service: TimerService,
        name: String?,
        verbIt: String,
        verbEn: String,
    ): SkillResult {
        val all = service.list().filter { !it.ringing }
        return when {
            name != null && service.find(name) == null ->
                SkillResult.say(
                    if (ctx.lang == Lang.IT) "Non trovo il timer $name." else "I can't find a timer named $name.",
                )
            all.isEmpty() ->
                SkillResult.say(if (ctx.lang == Lang.IT) "Nessun timer attivo." else "No timers are running.")
            all.size > 1 ->
                SkillResult.say(
                    if (ctx.lang == Lang.IT) "Quale timer vuoi $verbIt? ${namesList(all, ctx.lang)}"
                    else "Which timer should I $verbEn? ${namesList(all, ctx.lang)}",
                )
            else ->
                SkillResult.say(
                    if (ctx.lang == Lang.IT) "Non riesco a $verbIt il timer." else "I couldn't $verbEn the timer.",
                )
        }
    }

    private fun statusLine(t: TimerInfo, lang: Lang): String {
        val left = Durations.speak(t.remainingSeconds.coerceAtLeast(0), lang)
        return when {
            t.ringing && lang == Lang.IT -> "${t.label} sta suonando"
            t.ringing -> "${t.label} is ringing"
            t.paused && lang == Lang.IT -> "${t.label}: in pausa, rimangono $left"
            t.paused -> "${t.label}: paused, $left left"
            lang == Lang.IT -> "${t.label}: mancano $left"
            else -> "${t.label}: $left left"
        }
    }

    private fun cardFor(t: TimerInfo) = Card.Countdown(t.id, t.label, t.totalSeconds, t.startedAtMillis)

    private fun namesList(timers: List<TimerInfo>, lang: Lang): String =
        timers.joinToString(if (lang == Lang.IT) ", " else ", ") { it.name ?: it.label }

    companion object {
        const val MAX_SECONDS = 24 * 3600
    }
}
