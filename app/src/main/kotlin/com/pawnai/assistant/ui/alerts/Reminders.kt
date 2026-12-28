package com.pawnai.assistant.ui.alerts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.alerts.AlertDesk
import com.pawnai.assistant.phonebridge.Alert
import com.pawnai.assistant.ui.hud.HudAction
import com.pawnai.assistant.ui.hud.HudButton
import com.pawnai.assistant.ui.hud.HudCard
import com.pawnai.assistant.ui.hud.HudIcon
import com.pawnai.assistant.ui.hud.HudIconButton
import com.pawnai.assistant.ui.hud.HudIcons
import com.pawnai.assistant.ui.hud.HudLoading
import com.pawnai.assistant.ui.hud.HudRow
import com.pawnai.assistant.ui.hud.HudSheet
import com.pawnai.assistant.ui.hud.HudState
import com.pawnai.assistant.ui.hud.HudSwitchRow
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.SectionHeader
import kotlinx.coroutines.flow.update

/** On the Console: reminders that went off and still wait for an answer. */
@Composable
fun DueReminders(app: AppContainer, onAll: () -> Unit) {
    val book by app.alerts.book.collectAsStateWithLifecycle()
    val due = book.reminders.filter { it.state == Alert.State.RUNG }
    if (due.isEmpty()) return
    HudCard(Pawn.Amber, Modifier.padding(top = 8.dp)) {
        due.take(3).forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                HudIcon(HudIcons.Bell, null, tint = Pawn.Amber, size = 16.dp)
                Spacer(Modifier.width(8.dp))
                HudText(r.text, Modifier.weight(1f), maxLines = 3)
                HudButton("10 min", quiet = true, color = Pawn.Muted) { app.alerts.snooze(r.key, System.currentTimeMillis() + 10 * 60_000L) }
                HudIconButton(HudIcons.Check, "Done", tint = Pawn.Speak) { app.alerts.done(r.id) }
            }
        }
        if (due.size > 3) HudButton("${due.size - 3} more", quiet = true, onClick = onAll)
    }
}

/** Everything that will ring: reminders to tick off or put off, and the day's calls. */
@Composable
fun RemindersScreen(app: AppContainer, onBridge: () -> Unit, onShown: () -> Unit) {
    val book by app.alerts.book.collectAsStateWithLifecycle()
    val sync by app.alerts.sync.collectAsStateWithLifecycle()
    val settings by app.alerts.settings.collectAsStateWithLifecycle()
    val bridge by app.bridgeSettings.state.collectAsStateWithLifecycle()
    val now = rememberNow(30_000)
    var picked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { app.alerts.sync() }
    if (!bridge.registered) {
        HudState("This phone is not linked to pawn-server.", icon = HudIcons.Link, detail = "Reminders and calls live there.", action = "link it", onAction = onBridge)
        return
    }
    val (waiting, fired) = book.reminders.partition { it.state == Alert.State.WAITING }
    val calls = book.calls.filter { it.over > now }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "sync") {
            when (sync) {
                AlertDesk.Sync.UNSUPPORTED -> HudText("The server is too old to share its reminders: update pawn-server.", color = Pawn.Amber, style = HudType.small)
                AlertDesk.Sync.FAILED -> HudText("Server not reachable: this is the last list it sent. It still rings.", color = Pawn.Amber, style = HudType.small)
                else -> {}
            }
        }
        if (book.reminders.isEmpty() && calls.isEmpty() && sync != AlertDesk.Sync.UNSUPPORTED) item(key = "empty") {
            if (sync == AlertDesk.Sync.NEVER) HudLoading("reading reminders")
            else HudState("Nothing to remember.", icon = HudIcons.Bell, detail = "Say “ricordami di chiamare Anna alle 17” or “remind me to call Anna at 5”.")
        }
        section("due", fired, now, Pawn.Amber) { picked = it }
        section("coming up", waiting, now, Pawn.Cyan) { picked = it }
        if (calls.isNotEmpty()) {
            item(key = "calls") { SectionHeader("calls") }
            items(calls, key = { it.key }) { c ->
                HudRow(
                    c.text, Modifier.animateItem(), subtitle = alertTime(c.start, now), subtitleColor = Pawn.Cyan,
                    leading = { HudIcon(HudIcons.Calendar, null) }, trailing = { HudIcon(HudIcons.Chevron, "Show the briefing", tint = Pawn.Muted, size = 16.dp) },
                ) { app.alerts.brief(c)?.let { app.alerts.show(it); onShown() } }
            }
        }
        item(key = "settings") {
            Column {
                SectionHeader("on this phone")
                HudSwitchRow(
                    "Ring here", settings.ring, { v -> app.alerts.update { it.copy(ring = v) } }, detail = "Its own alarms: they go off with no connection too.",
                    warning = if (settings.ring && !app.alerts.notificationsAllowed) "Notifications are off for Pawn: allow them in the phone's settings." else "",
                )
                HudSwitchRow(
                    "Say it aloud", settings.aloud, { v -> app.alerts.update { it.copy(aloud = v) } }, enabled = settings.ring,
                    detail = "Never while recording, on a call or when the phone is silenced.",
                )
            }
        }
    }
    val r = picked?.let { book[it] }
    if (r != null) HudSheet({ picked = null }, r.text, Pawn.Amber) {
        HudText(alertTime(r.at, now) + if (r.guess) " · pawn picked the time" else "", color = Pawn.Muted, style = HudType.small)
        HudAction(HudIcons.Check, "Done", Pawn.Speak) { app.alerts.done(r.id); picked = null }
        fun later(until: Long) { app.alerts.snooze(r.key, until); picked = null }
        HudAction(HudIcons.Moon, "In 10 minutes") { later(System.currentTimeMillis() + 10 * 60_000L) }
        HudAction(HudIcons.Moon, "In an hour") { later(System.currentTimeMillis() + 3_600_000L) }
        HudAction(HudIcons.Calendar, "Tomorrow at 9") { later(tomorrowMorning(System.currentTimeMillis())) }
    }
}

private fun LazyListScope.section(title: String, rows: List<Alert>, now: Long, color: Color, onPick: (String) -> Unit) {
    if (rows.isEmpty()) return
    item(key = title) { SectionHeader(title) }
    items(rows, key = { it.key }) { r ->
        HudRow(
            r.text, Modifier.animateItem(), subtitle = alertTime(r.at, now) + if (r.guess) " · guessed" else "", subtitleColor = color,
            leading = { HudIcon(HudIcons.Bell, null, tint = color) }, trailing = { HudIcon(HudIcons.More, "Done or later", tint = Pawn.Muted) },
        ) { onPick(r.key) }
    }
}
