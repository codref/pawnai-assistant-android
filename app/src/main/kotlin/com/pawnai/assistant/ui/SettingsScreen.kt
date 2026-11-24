package com.pawnai.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** pawn-server connection: URL + token (token is write-only: shown as set / not set). */
@Composable
fun SettingsScreen(url: String, hasToken: Boolean, status: String, onSave: (String, String?) -> Unit, onTest: () -> Unit) {
    var u by remember { mutableStateOf(url) }
    var t by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().background(Pawn.Void).imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("PAWN SERVER", color = Pawn.Cyan, fontFamily = FontFamily.Monospace, letterSpacing = 4.sp)
        Text(
            "Free-form talk and anything no local skill handles goes to pawn-server's /v1/pawn/voice.",
            color = Pawn.Muted, fontSize = 13.sp,
        )
        OutlinedTextField(u, { u = it }, Modifier.fillMaxWidth(), label = { Text("Server URL") }, placeholder = { Text("http://192.168.1.61:8000") }, singleLine = true)
        OutlinedTextField(
            t, { t = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(if (hasToken) "Token (stored, leave empty to keep)" else "Token") },
            visualTransformation = PasswordVisualTransformation(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onSave(u, t.ifEmpty { null }); t = "" }) { Text("Save") }
            OutlinedButton(onClick = onTest) { Text("Test connection") }
        }
        if (status.isNotEmpty()) Text(status, color = Pawn.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}
