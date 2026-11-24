package com.pawnai.assistant.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.session.SessionState
import androidx.compose.foundation.clickable
import com.pawnai.assistant.sdk.Card
import com.pawnai.assistant.sdk.Lang

/** Text console over the real router + skills. Stand-in until the voice session UI lands. */
@Composable
fun ConsoleScreen(
    turns: List<TurnEntry>,
    session: SessionState,
    llmReady: Boolean,
    onMic: (Lang) -> Unit,
    onSubmit: (String, Lang) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var lang by remember { mutableStateOf(Lang.IT) }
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
            Column {
                Text("PAWN", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, fontSize = 22.sp, letterSpacing = 6.sp)
                Text(
                    when (session) {
                        SessionState.Idle -> "tap the ring to talk · ${turns.size} turns" + if (llmReady) " · gemma" else ""
                        is SessionState.Listening -> (if (session.followUp) "follow-up · " else "") + if (session.hearing) "hearing…" else "listening…"
                        is SessionState.Thinking -> "thinking…"
                        is SessionState.Speaking -> "speaking · talk to interrupt"
                    },
                    color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
                val live = when (session) {
                    is SessionState.Listening -> session.partial
                    is SessionState.Thinking -> session.text
                    else -> ""
                }
                if (live.isNotEmpty()) Text("› $live", color = Pawn.Text, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(turns) { TurnCard(it) }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Lang.entries.forEach { l ->
                FilterChip(selected = lang == l, onClick = { lang = l }, label = { Text(l.code.uppercase()) })
                Spacer(Modifier.width(6.dp))
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(if (lang == Lang.IT) "che ore sono?" else "what time is it?") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            TextButton(onClick = { send() }) { Text("▶") }
        }
    }
}

@Composable
private fun TurnCard(t: TurnEntry) {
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
            is Card.Countdown -> Text("⏱ ${c.label}", color = Pawn.Amber, modifier = Modifier.padding(top = 4.dp))
            is Card.Message -> Text("${c.title}: ${c.body}", color = Pawn.Amber, modifier = Modifier.padding(top = 4.dp))
            null -> {}
        }
    }
}

/** Placeholder presence: a breathing ring coloured by session state (HUD palette). Full presence.js port later. */
@Composable
private fun Presence(modifier: Modifier, session: SessionState) {
    val (color, period) = when (session) {
        SessionState.Idle -> Pawn.Cyan to 1800
        is SessionState.Listening -> (if (session.hearing) Pawn.Amber else Pawn.Cyan) to 500
        is SessionState.Thinking -> Pawn.Think to 350
        is SessionState.Speaking -> Pawn.Speak to 600
    }
    val t = rememberInfiniteTransition(label = "presence")
    val pulse by t.animateFloat(0.7f, 1f, infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            drawCircle(Pawn.CyanDim, radius = r, style = Stroke(2f))
            drawCircle(color, radius = r * pulse * 0.8f, style = Stroke(4f))
            drawCircle(color.copy(alpha = 0.25f), radius = r * pulse * 0.45f, center = Offset(size.width / 2, size.height / 2))
        }
    }
}
