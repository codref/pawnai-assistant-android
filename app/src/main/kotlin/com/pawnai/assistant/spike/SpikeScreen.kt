package com.pawnai.assistant.spike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.ui.Pawn

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpikeScreen(running: Boolean, onRun: (String) -> Unit, header: @Composable () -> Unit = {}) {
    val lines by SpikeLog.lines.collectAsState()
    Column(Modifier.fillMaxSize().background(Pawn.Void).padding(horizontal = 16.dp)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item { Column(Modifier.padding(vertical = 8.dp)) { header() } }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("stt", "echo", "bargein", "wakefile", "battery", "llm").forEach { p ->
                        OutlinedButton(onClick = { onRun(p) }, enabled = !running) { Text(p.uppercase()) }
                    }
                }
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 12.dp)) }
            items(lines) {
                Text(it, color = if (it.startsWith("==")) Pawn.Cyan else Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 11.sp)
            }
        }
    }
}
