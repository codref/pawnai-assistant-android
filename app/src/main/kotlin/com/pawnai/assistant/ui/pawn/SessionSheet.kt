package com.pawnai.assistant.ui.pawn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.access.AccessState
import com.pawnai.assistant.pawn
import com.pawnai.assistant.skills.pawn.PawnServerClient
import com.pawnai.assistant.skills.pawn.PawnSessionInfo
import com.pawnai.assistant.skills.pawn.PawnSkill
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudChip
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLabel
import com.pawnai.assistant.ui.hud.HudRule
import com.pawnai.assistant.ui.hud.HudSheet
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.hudFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The session panel (`⋯` or `/session`): what the current conversation is, and what can be done with it.
 * Today pawn-server keeps one rolling conversation per device: new, resume (claim another device's
 * thread), end, access and model. Listing, forking and deleting are shown but greyed until the server
 * grows them ([PawnSkill.CAPABILITIES]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionSheet(
    app: AppContainer,
    info: PawnSessionInfo,
    access: AccessState,
    onDismiss: () -> Unit,
    /** Runs a slash command by name (`new`, `resume`, …). */
    onRun: (String) -> Unit,
    onModel: (String) -> Unit,
) {
    val config by app.brainSettings.config.collectAsState()
    var models by remember { mutableStateOf<List<String>?>(null) }
    var modelsError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val s = app.brain.server
        if (!s.configured) { modelsError = "server not set"; return@LaunchedEffect }
        runCatching { withContext(Dispatchers.IO) { PawnServerClient(s.url, s.token).models() } }
            .onSuccess { models = it }.onFailure { modelsError = it.message }
    }
    HudSheet(onDismiss, "session") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.fillMaxWidth().hudFrame(Pawn.CyanDim).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Field("conversation", info.conversation ?: "— (opened on the next turn)")
                Field("state", if (info.live) "live · holding the floor" else "idle · resumes on the next turn")
                Field("model", info.model ?: config.pawnModel.ifBlank { "server default" })
                Field(
                    "access",
                    when (access) {
                        is AccessState.Unlocked -> "FULL · tools and sessions"
                        AccessState.Pending -> "waiting for the fingerprint…"
                        AccessState.Locked -> "CHAT · no server tools"
                    },
                    color = if (access is AccessState.Unlocked) Pawn.Fault else Pawn.Text,
                )
            }

            HudLabel("conversation")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HudButton("new", icon = HudIcons.Plus) { onRun("new") }
                HudButton("resume here", icon = HudIcons.Link) { onRun("resume") }
                HudButton("end", color = Pawn.Muted) { onRun("end") }
                if (access is AccessState.Unlocked) HudButton("lock", danger = true) { onRun("lock") }
                else HudButton("unlock full", color = Pawn.Amber) { onRun("unlock") }
            }

            HudLabel("model")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HudChip("DEFAULT", Pawn.Cyan, filled = config.pawnModel.isBlank()) { onModel("") }
                models?.forEach { m -> HudChip(m, Pawn.Cyan, filled = config.pawnModel == m) { onModel(m) } }
            }
            when {
                modelsError != null -> HudText("models: $modelsError", color = Pawn.Fault, style = HudType.small)
                models == null -> HudText("loading models…", color = Pawn.Muted, style = HudType.small)
            }

            HudRule()
            HudLabel("needs pawn-server", color = Pawn.Muted)
            val caps = PawnSkill.CAPABILITIES
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                HudButton("list", enabled = caps.list) { onRun("sessions") }
                HudButton("fork", enabled = caps.fork) { onRun("fork") }
                HudButton("delete", enabled = caps.delete, danger = true) { onRun("delete") }
            }
            HudText("The server keeps one rolling conversation per device; history, forks and deletes need new endpoints.", color = Pawn.Muted, style = HudType.micro)
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Field(label: String, value: String, color: Color = Pawn.Text) {
    Row(verticalAlignment = Alignment.Top) {
        HudLabel(label, modifier = Modifier.width(96.dp).padding(top = 2.dp), style = HudType.micro)
        HudText(value, color = color, style = HudType.small)
    }
}
