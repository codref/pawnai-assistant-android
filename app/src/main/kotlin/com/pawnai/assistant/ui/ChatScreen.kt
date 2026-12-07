package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.TurnEntry
import com.pawnai.assistant.sdk.Lang
import kotlinx.coroutines.launch

/**
 * Typed conversation, swiped in from the Console: the same turn cards (voice turns carry 🎙), built for
 * reading and typing. Replies are silent unless [speak] is on.
 *
 * [active] = this page is the one on screen: it takes the focus (keyboard up) and gives it back when left.
 */
@Composable
fun ChatScreen(
    turns: List<TurnEntry>,
    active: Boolean,
    onBack: () -> Unit,
    speak: Boolean,
    onSpeak: (Boolean) -> Unit,
    languages: List<Lang>,
    lang: Lang,
    locked: Boolean,
    onLang: (Lang?) -> Unit,
    timers: com.pawnai.assistant.sdk.TimerService? = null,
    onTimerClick: ((String) -> Unit)? = null,
    onSubmit: suspend (String, Lang) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val items = turns.size + if (pending != null) 1 else 0

    LaunchedEffect(items) { if (items > 0) listState.animateScrollToItem(items - 1) }
    LaunchedEffect(active) {
        if (active) { runCatching { focus.requestFocus() }; keyboard?.show() }
        else { keyboard?.hide(); focusManager.clearFocus() }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || pending != null) return
        input = ""
        pending = text
        scope.launch {
            try { onSubmit(text, lang) } finally { pending = null }
        }
    }

    Column(Modifier.fillMaxSize().background(Pawn.Void).imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹", color = Pawn.Cyan, fontSize = 26.sp) }
            Text("CHAT", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, letterSpacing = 4.sp)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { onSpeak(!speak) }) {
                Text(
                    if (speak) "🔊 spoken" else "🔇 silent",
                    color = if (speak) Pawn.Speak else Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
            }
        }
        if (items == 0) {
            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (lang.canonical == Lang.IT) "Scrivi a Pawn. La voce resta sulla Console." else "Type to Pawn. Voice stays on the Console.",
                    color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(turns) { TurnCard(it, timers, onTimerClick) }
                pending?.let { p -> item { PendingCard(p) } }
            }
        }
        Spacer(Modifier.height(8.dp))
        LanguageChips(languages, lang, locked, onLang)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f).focusRequester(focus),
                minLines = 1,
                maxLines = 5,
                placeholder = { Text(if (lang.canonical == Lang.IT) "che ore sono?" else "what time is it?") },
            )
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = ::send, enabled = input.isNotBlank() && pending == null) {
                Text("▶", fontSize = 20.sp)
            }
        }
    }
}

/** The message just sent, while the brain works on it. */
@Composable
private fun PendingCard(text: String) {
    Column(
        Modifier.fillMaxWidth()
            .background(Pawn.Panel, CutCornerShape(topEnd = 12.dp))
            .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 12.dp))
            .padding(12.dp),
    ) {
        Text("› $text", color = Pawn.Text)
        Text("thinking…", color = Pawn.Muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    }
}
