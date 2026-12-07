package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.session.SessionState

/** Text console over the real router + skills. Stand-in until the voice session UI lands. */
@Composable
fun ConsoleScreen(
    turns: List<TurnEntry>,
    session: SessionState,
    llm: String?,
    isAssistant: Boolean,
    onSetAssistant: () -> Unit,
    onSettings: () -> Unit,
    handsFree: Boolean = false,
    onHandsFree: ((Boolean) -> Unit)? = null,
    onMic: (Lang) -> Unit,
    statusRow: @Composable () -> Unit = {},
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
    /** Enabled languages and the current one; a tap locks a language, a second tap goes back to auto. */
    languages: List<Lang> = listOf(Lang.IT, Lang.EN),
    lang: Lang = Lang.IT,
    locked: Boolean = false,
    onLang: (Lang?) -> Unit = {},
    onSubmit: (String, Lang) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) listState.animateScrollToItem(turns.size - 1) }

    fun send() {
        if (input.isNotBlank()) { onSubmit(input.trim(), lang); input = "" }
    }

    Column(
        Modifier.fillMaxSize().background(Pawn.Void).imePadding().padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Presence(Modifier.size(72.dp).clickable { onMic(lang) }, session)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("PAWN", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, fontSize = 22.sp, letterSpacing = 6.sp)
                Text(
                    if (session == SessionState.Idle) "tap the ring to talk · ${turns.size} turns" + (llm?.let { " · $it" } ?: "")
                    else statusLine(session),
                    color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
                val live = when (session) {
                    is SessionState.Listening -> session.partial
                    is SessionState.Thinking -> session.text
                    else -> ""
                }
                if (live.isNotEmpty()) Text("› $live", color = Pawn.Text, fontSize = 14.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = onSettings) {
                    Text("⚙", color = Pawn.Cyan, fontSize = 24.sp)
                }
                if (onHandsFree != null) {
                    Switch(
                        checked = handsFree,
                        onCheckedChange = onHandsFree,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Pawn.Void,
                            checkedTrackColor = Pawn.Speak,
                            uncheckedThumbColor = Pawn.Muted,
                            uncheckedTrackColor = Pawn.Panel,
                            uncheckedBorderColor = Pawn.CyanDim,
                        ),
                    )
                    Text(
                        "hands-free",
                        color = if (handsFree) Pawn.Speak else Pawn.Muted,
                        fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                    )
                }
            }
        }
        statusRow()
        if (!isAssistant) {
            TextButton(onClick = onSetAssistant) {
                Text("Set Pawn as the phone's assistant (long-press home / power) ›", color = Pawn.Amber, fontSize = 13.sp)
            }
        }
        if (timers != null) {
            Spacer(Modifier.height(10.dp))
            ActiveTimersBar(timers, onTimerClick = onTimerClick)
        }
        Spacer(Modifier.height(16.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(turns) { TurnCard(it, timers, onTimerClick) }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            languages.forEach { l ->
                FilterChip(
                    selected = lang == l,
                    onClick = { onLang(if (locked && lang == l) null else l) },
                    label = { Text(l.code.uppercase() + if (locked && lang == l) " ·" else "") },
                )
                Spacer(Modifier.width(6.dp))
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(if (lang.canonical == Lang.IT) "che ore sono?" else "what time is it?") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            TextButton(onClick = { send() }) { Text("▶") }
        }
    }
}

@Composable
fun TurnCard(
    t: TurnEntry,
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(Pawn.Panel, CutCornerShape(topEnd = 12.dp))
            .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 12.dp))
            .padding(12.dp),
    ) {
        Text("› ${t.utterance}", color = Pawn.Text)
        Text(
            (if (t.voice) "🎙 " else "") + "${t.route.name.lowercase()} · ${t.intentId ?: t.skillId ?: "—"} · ${t.millis} ms",
            color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
        )
        if (t.reply.isNotEmpty()) Text(t.reply, color = Pawn.Speak, modifier = Modifier.padding(top = 4.dp))
        when (val c = t.card) {
            is Card.Countdown -> CountdownHud(c, timers, Modifier.padding(top = 6.dp), onTimerClick)
            is Card.Message -> MarkdownLite(
                c.body,
                Modifier.padding(top = 6.dp).fillMaxWidth()
                    .border(1.dp, Pawn.CyanDim.copy(alpha = 0.5f), CutCornerShape(topEnd = 8.dp))
                    .padding(8.dp),
            )
            null -> {}
        }
    }
}

