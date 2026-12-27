@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.pawnai.assistant.ui.pawn

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.access.AccessState
import com.pawnai.assistant.commands.Slash
import com.pawnai.assistant.commands.SlashCommand
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.sdk.TimerService
import com.pawnai.assistant.ui.BlockView
import com.pawnai.assistant.ui.CountdownHud
import com.pawnai.assistant.ui.HudButton
import com.pawnai.assistant.ui.HudChip
import com.pawnai.assistant.ui.HudKey
import com.pawnai.assistant.ui.HudPrompt
import com.pawnai.assistant.ui.HudSmallShape
import com.pawnai.assistant.ui.NeonTitle
import com.pawnai.assistant.ui.Pawn
import com.pawnai.assistant.ui.PawnDisplay
import com.pawnai.assistant.ui.PawnMono
import com.pawnai.assistant.ui.neonGlow
import com.pawnai.assistant.ui.rememberBlink
import com.pawnai.assistant.ui.scanlines
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/** What the deck needs from the activity: work that must outlive the page (it runs on the activity's scope). */
interface DeckHost {
    /** A typed turn, routed like speech. */
    suspend fun submit(text: String, lang: Lang)
    /** Run a skill intent directly; [shown] is what the log shows. False = no such intent. */
    suspend fun command(intent: String, slots: Map<String, Any>, shown: String, lang: Lang): Boolean
    /** Read [text] out now. */
    fun say(text: String, lang: Lang)
}

/**
 * The Pawn deck: the drill-down page for working with Pawn. A dense terminal log of the turns (voice ones
 * carry 🎙), where a long-press on any block of a reply starts picking: tap more blocks (across replies),
 * then quote them into the prompt, ask about them, copy, pin or hear them. `/` opens the command palette
 * (session, access, model, voice, deck) so most things need no typing or speaking; `⋯` the session panel.
 *
 * [active] = this page is settled on screen: the prompt takes the focus then, never mid-swipe.
 */
@Composable
fun PawnDeck(
    app: AppContainer,
    deck: DeckState,
    host: DeckHost,
    turns: List<TurnEntry>,
    active: Boolean,
    lang: Lang,
    speak: Boolean,
    onSpeak: (Boolean) -> Unit,
    onBack: () -> Unit,
    onTimerClick: ((String) -> Unit)? = null,
) {
    var input by remember { mutableStateOf(TextFieldValue("")) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboardManager.current
    val info by app.brain.pawn.info.collectAsState()
    val access by app.access.state.collectAsState()
    val it = lang.canonical == Lang.IT

    val shown = remember(turns, deck.clearedAt) { turns.filter { t -> t.atMillis > deck.clearedAt } }
    val notes = deck.notes.filter { n -> n.atMillis > deck.clearedAt }
    // Newest first (the list is bottom-anchored): turns and the deck's own notes interleaved by time.
    val log: List<Any> = remember(shown, notes.size, deck.clearedAt) {
        (shown.map { t -> t.atMillis to (t as Any) } + notes.map { n -> n.atMillis to (n as Any) })
            .sortedByDescending { p -> p.first }.map { p -> p.second }
    }

    LaunchedEffect(log.size, deck.pending) { if (listState.firstVisibleItemIndex <= 1) listState.scrollToItem(0) }
    LaunchedEffect(active) {
        if (!active) { keyboard?.hide(); focusManager.clearFocus() }
    }

    fun setInput(text: String, cursor: Int = text.length) { input = TextFieldValue(text, TextRange(cursor)) }
    fun focusPrompt() { runCatching { focus.requestFocus() }; keyboard?.show() }

    fun lastReply(): TurnEntry? = shown.lastOrNull { t -> t.reply.isNotBlank() || t.card is Card.Message }

    fun runIntent(c: SlashCommand, args: String) {
        val intent = c.intent ?: return
        if (c.slot != null && args.isBlank()) { deck.note("usage: /${c.name} ${c.args.orEmpty()}", Pawn.Amber); return }
        val slots: Map<String, Any> = if (c.slot != null) mapOf(c.slot to args) else emptyMap()
        val shownAs = "/${c.name}" + if (args.isNotBlank()) " $args" else ""
        deck.pending = shownAs
        scope.launch {
            try {
                if (!host.command(intent, slots, shownAs, lang)) deck.note("/${c.name}: not available on this phone", Pawn.Fault)
            } finally { deck.pending = null }
        }
    }

    fun runSlash(text: String) {
        val cmd = Slash.parse(text) ?: return
        val c = Slash.resolve(cmd.name)
        if (c == null) { deck.note("unknown command /${cmd.name} · /help lists them", Pawn.Fault); return }
        if (!c.available) { deck.note("/${c.name}: needs pawn-server support (not there yet)", Pawn.Amber); return }
        when (c.name) {
            "session" -> deck.sheetOpen = true
            "model" -> if (cmd.args.isBlank()) deck.sheetOpen = true else {
                app.brainSettings.setPawnModel(cmd.args)
                deck.note("model → ${cmd.args}", Pawn.Cyan)
            }
            "repeat" -> lastReply()?.let { t -> host.say(t.reply, lang) } ?: deck.note("nothing to repeat")
            "speak" -> {
                val on = when (cmd.args.lowercase()) { "on" -> true; "off" -> false; else -> !speak }
                onSpeak(on); deck.note(if (on) "replies spoken" else "replies silent", Pawn.Cyan)
            }
            "lang" -> {
                val mode = when (cmd.args.lowercase()) { "", "auto" -> LanguageControl.AUTO; else -> cmd.args.lowercase() }
                if (app.language.setMode(mode)) deck.note("language → $mode", Pawn.Cyan) else deck.note("language $mode isn't enabled", Pawn.Fault)
            }
            "pick" -> { deck.startPicking(); deck.note(if (it) "tocca i blocchi da scegliere" else "tap the blocks to pick") }
            "copy" -> lastReply()?.let { t ->
                clipboard.setText(AnnotatedString(plain(pickable(t)))); deck.note("copied", Pawn.Cyan)
            } ?: deck.note("nothing to copy")
            "pins" -> if (cmd.args.equals("clear", true)) { deck.pins.clear(); deck.note("pins cleared") }
                else deck.note(if (deck.pins.isEmpty()) "no pins · long-press a reply, pick, PIN" else "${deck.pins.size} pinned (top of the log)")
            "clear" -> { deck.clearedAt = System.currentTimeMillis(); deck.endPicking() }
            "help" -> deck.note(Slash.ALL.joinToString("\n") { s ->
                "/${s.name}${s.args?.let { a -> " $a" }.orEmpty()} — ${s.summary}${if (s.available) "" else " (needs server)"}"
            })
            else -> runIntent(c, cmd.args)
        }
    }

    fun send() {
        val text = input.text.trim()
        if (text.isEmpty() || deck.pending != null) return
        setInput("")
        if (Slash.parse(text) != null) { runSlash(text); return }
        val out = if (text.startsWith("//")) text.drop(1) else text
        deck.pending = out
        scope.launch { try { host.submit(out, lang) } finally { deck.pending = null } }
    }

    Column(
        Modifier.fillMaxSize().background(Pawn.Void).imePadding().scanlines(0.02f)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        SessionBar(info.conversation, info.model, info.live, access, speak, onSpeak, onBack, onSessions = { deck.sheetOpen = true })
        if (deck.pins.isNotEmpty()) PinStrip(deck)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (log.isEmpty() && deck.pending == null) EmptyDeck(it)
            else LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
            ) {
                deck.pending?.let { p -> item(key = "pending") { PendingRow(p) } }
                items(log, key = { e -> if (e is TurnEntry) "t${e.atMillis}" else "n${(e as DeckNote).atMillis}-${e.text.hashCode()}" }) { e ->
                    if (e is TurnEntry) LogTurn(e, deck, app.timers, onTimerClick) else NoteRow(e as DeckNote)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (deck.selecting) PickBar(
            count = deck.picked.size,
            onQuote = { setInput(input.text + quote(deck.pickedInOrder()) + "\n\n"); deck.endPicking(); focusPrompt() },
            onAsk = {
                val q = quote(deck.pickedInOrder())
                setInput("/ask \n$q", cursor = 5); deck.endPicking(); focusPrompt()
            },
            onCopy = { clipboard.setText(AnnotatedString(plain(deck.pickedInOrder()))); deck.endPicking(); deck.note("copied", Pawn.Cyan) },
            onPin = { deck.pinPicked() },
            onSay = { host.say(plain(deck.pickedInOrder()), lang) },
            onCancel = { deck.endPicking() },
        ) else {
            val query = input.text.takeIf { t -> t.startsWith("/") && !t.startsWith("//") && t.none { c -> c.isWhitespace() } }
            if (query != null) Palette(Slash.filter(query.drop(1))) { c ->
                if (c.args == null || !c.available) { setInput(""); runSlash("/${c.name}") } else setInput("/${c.name} ")
            }
            HudPrompt(
                value = input,
                onValueChange = { v -> input = v },
                placeholder = if (it) "scrivi a pawn · / comandi" else "type to pawn · / commands",
                onSend = ::send,
                focus = focus,
                accent = if (access is AccessState.Unlocked) Pawn.Fault else Pawn.Cyan,
            ) {
                HudKey("/") { setInput("/"); focusPrompt() }
                HudKey("▶", enabled = input.text.isNotBlank() && deck.pending == null, onClick = ::send)
            }
        }
    }

    if (deck.sheetOpen) SessionSheet(
        app = app,
        info = info,
        access = access,
        onDismiss = { deck.sheetOpen = false },
        onRun = { name -> deck.sheetOpen = false; runSlash("/$name") },
        onModel = { m -> app.brainSettings.setPawnModel(m); deck.note("model → ${m.ifBlank { "server default" }}", Pawn.Cyan) },
    )
}

private val clock = SimpleDateFormat("HH:mm", Locale.ROOT)

@Composable
private fun SessionBar(
    conversation: String?, model: String?, live: Boolean, access: AccessState,
    speak: Boolean, onSpeak: (Boolean) -> Unit, onBack: () -> Unit, onSessions: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("‹", color = Pawn.Cyan, fontSize = 24.sp, modifier = Modifier.clickable(onClick = onBack).padding(end = 8.dp))
        Column(Modifier.weight(1f)) {
            NeonTitle("PAWN//DECK", 16.sp)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onSessions)) {
                val dot = if (live) rememberBlink(1400) else 1f
                Box(Modifier.size(6.dp).alpha(dot).background(if (live) Pawn.Speak else Pawn.Muted, HudSmallShape))
                Spacer(Modifier.width(6.dp))
                Text(
                    (conversation?.let { c -> "#" + c.substringAfter(':').takeLast(6) } ?: "no session") + " · " + (model ?: "default"),
                    color = Pawn.Muted, fontFamily = PawnMono, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val (accColor, accLabel) = when (access) {
            is AccessState.Unlocked -> Pawn.Fault to "FULL"
            AccessState.Pending -> Pawn.Amber to "AUTH…"
            AccessState.Locked -> Pawn.Cyan to "CHAT"
        }
        HudChip(accLabel, accColor, filled = access is AccessState.Unlocked, onClick = onSessions)
        HudKey(if (speak) "🔊" else "🔇", color = if (speak) Pawn.Speak else Pawn.Muted) { onSpeak(!speak) }
        HudKey("⋯", onClick = onSessions)
    }
}

@Composable
private fun EmptyDeck(it: Boolean) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("> _", color = Pawn.Cyan, fontFamily = PawnMono, fontSize = 22.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            if (it) "scrivi a pawn · / per i comandi\ntieni premuto una risposta per sceglierne dei pezzi"
            else "type to pawn · / for commands\nlong-press a reply to pick pieces of it",
            color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LogTurn(t: TurnEntry, deck: DeckState, timers: TimerService?, onTimerClick: ((String) -> Unit)?) {
    val replyBlocks = remember(t) { splitBlocks(t.reply) }
    val blocks = remember(t) { pickable(t) }
    val haptic = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text("›", color = Pawn.Cyan, fontFamily = PawnMono, fontSize = 14.sp)
            Spacer(Modifier.width(6.dp))
            Text(t.utterance, color = Pawn.Text, fontFamily = PawnMono, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(clock.format(Date(t.atMillis)), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 10.sp)
        }
        Text(
            (if (t.voice) "🎙 " else "") + "${t.route.name.lowercase()} · ${t.intentId ?: t.skillId ?: "—"} · ${t.millis} ms",
            color = Pawn.Muted.copy(alpha = 0.8f), fontFamily = PawnMono, fontSize = 10.sp, modifier = Modifier.padding(start = 14.dp),
        )
        Column(Modifier.padding(start = 4.dp, top = 4.dp)) {
            blocks.forEachIndexed { i, b ->
                val pick = Pick(t.atMillis, i)
                val picked = pick in deck.picked
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                        .background(if (picked) Pawn.Cyan.copy(alpha = 0.08f) else Color.Transparent)
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() }, indication = null,
                            onClick = { if (deck.selecting) deck.toggle(pick, b) },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (deck.selecting) deck.toggle(pick, b) else deck.startPicking(pick, b)
                            },
                        ),
                ) {
                    Gutter(picked, deck.selecting)
                    Spacer(Modifier.width(8.dp))
                    BlockView(b, if (i < replyBlocks.size) Pawn.Speak else Pawn.Text, Modifier.padding(vertical = 2.dp).weight(1f))
                }
            }
        }
        (t.card as? Card.Countdown)?.let { c -> CountdownHud(c, timers, Modifier.padding(top = 6.dp, start = 14.dp), onTimerClick) }
    }
}

/** The block's left rule: faint normally, a tick to aim at while picking, lit when picked. */
@Composable
private fun Gutter(picked: Boolean, selecting: Boolean) {
    val c = when {
        picked -> Pawn.Cyan
        selecting -> Pawn.CyanDim
        else -> Pawn.CyanDim.copy(alpha = 0.35f)
    }
    Box(
        Modifier.width(if (selecting) 6.dp else 2.dp).fillMaxHeight()
            .background(c)
            .let { m -> if (picked) m.neonGlow(Pawn.Cyan, spread = 3.dp) else m },
    )
}

@Composable
private fun NoteRow(n: DeckNote) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text("//", color = n.color.copy(alpha = 0.6f), fontFamily = PawnMono, fontSize = 11.sp)
        Spacer(Modifier.width(6.dp))
        Text(n.text, color = n.color, fontFamily = PawnMono, fontSize = 11.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun PendingRow(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row {
            Text("›", color = Pawn.Cyan, fontFamily = PawnMono, fontSize = 14.sp)
            Spacer(Modifier.width(6.dp))
            Text(text, color = Pawn.Text, fontFamily = PawnMono, fontSize = 14.sp)
        }
        Text("thinking ▮", color = Pawn.Think.copy(alpha = rememberBlink(700)), fontFamily = PawnMono, fontSize = 11.sp, modifier = Modifier.padding(start = 14.dp))
    }
}

@Composable
private fun PinStrip(deck: DeckState) {
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(bottom = 6.dp)
            .background(Pawn.Panel, HudSmallShape)
            .drawBehind { drawLine(Pawn.Amber, Offset(0f, 0f), Offset(0f, size.height), 2.dp.toPx()) }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text("◆ PINNED · ${deck.pins.size}", color = Pawn.Amber, fontFamily = PawnDisplay, fontSize = 11.sp, letterSpacing = 2.sp, modifier = Modifier.weight(1f))
            Text(if (open) "▴" else "▾", color = Pawn.Amber, fontSize = 12.sp)
        }
        if (open) Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
            deck.pins.toList().forEach { p ->
                Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(vertical = 2.dp)) {
                    BlockView(p.block, Pawn.Text, Modifier.weight(1f))
                    Text("✕", color = Pawn.Muted, fontSize = 12.sp, modifier = Modifier.clickable { deck.pins.remove(p) }.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun PickBar(count: Int, onQuote: () -> Unit, onAsk: () -> Unit, onCopy: () -> Unit, onPin: () -> Unit, onSay: () -> Unit, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Pawn.Panel, HudSmallShape).neonGlow(Pawn.Cyan.copy(alpha = 0.5f), HudSmallShape, 4.dp)
            .padding(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (count == 0) "PICK · TAP BLOCKS" else "$count PICKED",
                color = Pawn.Cyan, fontFamily = PawnDisplay, fontSize = 12.sp, letterSpacing = 2.sp, modifier = Modifier.weight(1f),
            )
            HudKey("✕", color = Pawn.Muted, onClick = onCancel)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val on = count > 0
            HudButton("❝ quote", enabled = on, onClick = onQuote)
            HudButton("? ask", enabled = on, color = Pawn.Think, onClick = onAsk)
            HudButton("copy", enabled = on, onClick = onCopy)
            HudButton("◆ pin", enabled = on, color = Pawn.Amber, onClick = onPin)
            HudButton("say", enabled = on, color = Pawn.Speak, onClick = onSay)
        }
    }
}

@Composable
private fun Palette(commands: List<SlashCommand>, onPick: (SlashCommand) -> Unit) {
    if (commands.isEmpty()) return
    // The full list keeps the registry's order, by group; a filtered one is by rank, without headers.
    val grouped = commands.size == Slash.ALL.size
    Column(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).heightIn(max = 260.dp)
            .background(Pawn.Panel, HudSmallShape)
            .neonGlow(Pawn.Cyan.copy(alpha = 0.4f), HudSmallShape, 4.dp)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
    ) {
        var group: SlashCommand.Group? = null
        for (c in commands) {
            if (grouped && c.group != group) {
                group = c.group
                Text(c.group.name, color = Pawn.Muted.copy(alpha = 0.7f), fontFamily = PawnDisplay, fontSize = 9.sp, letterSpacing = 2.sp, modifier = Modifier.padding(start = 10.dp, top = 4.dp))
            }
            Row(
                Modifier.fillMaxWidth().clickable { onPick(c) }.padding(horizontal = 10.dp, vertical = 6.dp).alpha(if (c.available) 1f else 0.4f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("/${c.name}", color = Pawn.Cyan, fontFamily = PawnMono, fontSize = 13.sp)
                c.args?.let { a -> Text(" $a", color = Pawn.CyanDim, fontFamily = PawnMono, fontSize = 12.sp) }
                Spacer(Modifier.width(10.dp))
                Text(
                    c.summary + if (c.available) "" else " · needs server",
                    color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
