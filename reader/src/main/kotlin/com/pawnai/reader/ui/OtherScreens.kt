package com.pawnai.reader.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pawnai.reader.AppModel
import com.pawnai.reader.Screen
import com.pawnai.reader.core.Annotation
import com.pawnai.reader.core.Books
import com.pawnai.reader.core.KeyFile
import com.pawnai.reader.core.Pending
import com.pawnai.reader.core.PinLock
import com.pawnai.reader.core.WrongSecret
import com.pawnai.reader.ui.paper.Choice
import com.pawnai.reader.ui.paper.Field
import com.pawnai.reader.ui.paper.Heading
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.Nothing
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperBar
import com.pawnai.reader.ui.paper.PaperButton
import com.pawnai.reader.ui.paper.PaperIcon
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.Sheet
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.Toggle
import com.pawnai.reader.ui.paper.Turner
import com.pawnai.reader.ui.paper.tap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val MARK = 116.dp

/** Every recent mark, newest first; a tap goes to its page. */
@Composable
fun MarksScreen(model: AppModel) {
    var marks by remember { mutableStateOf<List<Pair<Annotation, String>>?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var pages by remember { mutableIntStateOf(1) }
    val turn = { by: Int -> page = (page + by).coerceIn(0, pages - 1) }
    DisposableEffect(Unit) { model.onTurn = turn; onDispose { model.onTurn = null } }
    LaunchedEffect(model.revision) {
        marks = model.read { o -> val titles = HashMap<String, String>(); o.store.recentAnnotations().map { a -> a to titles.getOrPut(a.itemId) { if (Books.isBook(a.itemId)) o.store.books.title(a.itemId) else o.store.item(a.itemId)?.title.orEmpty() } }.filter { it.second.isNotEmpty() } }
    }
    Column(Modifier.fillMaxSize().background(Paper.Sheet)) {
        PaperBar("Marks", onBack = { model.go(Screen.Vault) })
        val all = marks ?: return@Column
        if (all.isEmpty()) { Nothing("No marks yet", "Underline a line, draw a bar beside a paragraph, or write in the margin."); return@Column }
        BoxWithConstraints(Modifier.weight(1f)) {
            val per = (maxHeight / MARK).toInt().coerceAtLeast(1)
            LaunchedEffect(all.size, per) { pages = (all.size + per - 1) / per; page = page.coerceIn(0, pages - 1) }
            Column {
                for ((a, title) in all.drop(page * per).take(per)) Row(
                    Modifier.fillMaxWidth().height(MARK).tap(title) { model.go(if (Books.isBook(a.itemId)) Screen.Book(a.itemId, a.id) else Screen.Reader(a.itemId, a.id)) }
                        .drawBehind { drawLine(Paper.Mist, Offset(16.dp.toPx(), size.height), Offset(size.width - 16.dp.toPx(), size.height), 1.dp.toPx()) }.padding(horizontal = Space.l, vertical = Space.m),
                    horizontalArrangement = Arrangement.spacedBy(Space.l),
                ) {
                    PaperIcon(if (a.ink != null) Icon.Pen else Icon.Marks, size = 22.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        PaperText(a.body.ifBlank { a.anchor?.exact?.ifBlank { null }?.let { "“$it”" } ?: "Handwriting on page ${(a.anchor?.pdfPage ?: 0) + 1}" }, if (a.body.isBlank()) PaperType.lead else PaperType.body, lines = 2)
                        PaperText(listOf(title, a.anchor?.label.orEmpty()).filter { it.isNotEmpty() }.joinToString(" / "), PaperType.micro, lines = 1)
                    }
                    PaperText(if (a.pending) "TO SEND" else if (a.answer.isNotBlank()) "ANSWERED" else "", PaperType.micro)
                }
            }
        }
        Turner(page, pages, middle = "${page + 1} / $pages   ${all.size} MARKS", onTurn = turn)
    }
}

private enum class Ask { NONE, PAIR, PIN, PASSPHRASE, ERASE, UNPAIR }

@Composable
fun SettingsScreen(model: AppModel) {
    var ask by remember { mutableStateOf(Ask.NONE) }
    var used by remember { mutableLongStateOf(0L) }
    var unsent by remember { mutableIntStateOf(0) }
    var refused by remember { mutableStateOf<List<Pending>>(emptyList()) }
    LaunchedEffect(model.revision) { model.read { o -> used = o.files.used(); unsent = o.store.unsent(); refused = o.store.refused() } }
    val p = model.prefs
    Box(Modifier.fillMaxSize().background(Paper.Sheet)) {
        Column {
            PaperBar("Settings", onBack = { model.go(Screen.Vault) })
            Column(Modifier.padding(horizontal = Space.xl, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Heading("Pawn")
                PaperText(if (model.paired) "Paired with ${model.server}" else "Not paired")
                PaperText(
                    listOfNotNull(if (model.lastSync.isNotEmpty()) "Synced ${ago(model.lastSync)}" else null, "$unsent edits waiting", model.syncError.ifEmpty { null }, if (model.server.startsWith("http://")) "Not encrypted on the way" else null).joinToString(".  "),
                    PaperType.micro,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    if (model.paired) { PaperButton("Sync now", icon = Icon.Sync, filled = true, enabled = model.progress == null) { model.sync() }; PaperButton("Unpair") { ask = Ask.UNPAIR } }
                    else PaperButton("Pair", filled = true) { ask = Ask.PAIR }
                }
                if (refused.isNotEmpty()) {
                    PaperText("Pawn refused ${refused.size} of your edits: ${refused.first().error}. They are still on this device.", PaperType.body)
                    PaperButton("Discard them") { model.write { it.store.discardRefused() } }
                }
                Heading("On this device")
                PaperText("%.1f MB of pictures and audio".format(used / 1e6), PaperType.micro)
                Toggle("Save articles by themselves", "All unread and read ones, with their pictures. Archived ones on request.", p.autoDownload) { model.change(p.copy(autoDownload = it)) }
                PaperText("USE AT MOST", PaperType.micro)
                Choice(listOf(1 to "1 GB", 2 to "2 GB", 4 to "4 GB", 8 to "8 GB", 16 to "16 GB"), p.capGb) { model.change(p.copy(capGb = it)) }
                Heading("Vault")
                PaperText(
                    if (model.vault.hardware) "Encrypted with your passphrase and a key that cannot leave this device." else "This device has no usable key store: your passphrase alone protects the vault. Make it a long one.",
                    PaperType.micro,
                )
                PaperText("LOCK AFTER", PaperType.micro)
                Choice(listOf(1 to "1 min", 2 to "2 min", 5 to "5 min", 10 to "10 min", 30 to "30 min"), p.idleMinutes) { model.change(p.copy(idleMinutes = it)) }
                PaperText("WRONG PINS BEFORE THE PASSPHRASE IS NEEDED", PaperType.micro)
                Choice(PinLock.CHOICES.map { it to "$it" }, p.pinTries) { model.change(p.copy(pinTries = it)) }
                // Read again when coming back from the device's settings.
                val (sensor, enrolled) = remember(model.front, model.fingerSet) { model.sensor.present to model.sensor.enrolled }
                if (sensor && (enrolled || model.fingerSet)) Toggle(
                    "Unlock with a fingerprint", if (model.busy) "Working" else "Any finger registered on this device, instead of the PIN. After a restart the passphrase is still needed.", model.fingerSet,
                ) { model.useFinger(it) }
                else if (sensor) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Column(Modifier.weight(1f)) {
                        PaperText("Unlock with a fingerprint")
                        PaperText("No finger is registered on this device. Its settings do that, and ask for a screen lock first.", PaperType.micro)
                    }
                    val context = LocalContext.current
                    PaperButton("Register", icon = Icon.Finger) {
                        if (!registerFinger(context)) model.toast = "Open the device's settings and register a fingerprint there"
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PaperButton("Change PIN") { ask = Ask.PIN }
                    PaperButton("Passphrase") { ask = Ask.PASSPHRASE }
                    PaperButton("Erase", icon = Icon.Trash) { ask = Ask.ERASE }
                }
                PaperText("Panel: ${model.epd.name}", PaperType.micro)
            }
        }
        val close = { ask = Ask.NONE }
        when (ask) {
            Ask.NONE -> Unit
            Ask.PAIR -> PairSheet(model, close)
            Ask.PIN -> PinSheet(model, close)
            Ask.PASSPHRASE -> PassphraseSheet(model, close)
            Ask.ERASE -> EraseSheet(model, "Every article and note is removed from this device. " + if (unsent > 0) "$unsent edits were never sent to Pawn and would be lost." else "Pawn has all your notes.", close)
            Ask.UNPAIR -> Sheet("Unpair", close) {
                PaperText("The vault stays as it is and can still be read. Nothing syncs until you pair again.")
                PaperButton("Unpair", filled = true) { close(); model.unpair() }
            }
        }
    }
}

/** The device's own page for it. */
@Suppress("DEPRECATION")
private fun registerFinger(context: Context): Boolean =
    listOf(Settings.ACTION_FINGERPRINT_ENROLL, Settings.ACTION_SECURITY_SETTINGS).any { runCatching { context.startActivity(Intent(it)) }.isSuccess }

@Composable
private fun PinSheet(model: AppModel, onClose: () -> Unit) = Sheet("Change PIN", onClose) {
    var pin by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Field(pin, { pin = it }, "New PIN, ${PinLock.MIN_PIN} digits or more", secret = true, digits = true)
    Field(again, { again = it }, "Again", secret = true, digits = true)
    if (error.isNotEmpty()) PaperText(error)
    PaperButton("Change", filled = true) {
        error = PinLock.problem(pin.toCharArray()) ?: if (pin != again) "The two are not the same." else ""
        if (error.isEmpty()) scope.launch { withContext(Dispatchers.Default) { model.vault.changePin(pin.toCharArray()) }; model.toast = "PIN changed"; onClose() }
    }
}

@Composable
private fun PassphraseSheet(model: AppModel, onClose: () -> Unit) = Sheet("Change passphrase", onClose) {
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Field(old, { old = it }, "Current passphrase", secret = true)
        Field(new, { new = it }, "New passphrase, ${KeyFile.MIN_PASSPHRASE} characters or more", secret = true)
        Field(again, { again = it }, "Again", secret = true)
        if (error.isNotEmpty()) PaperText(error)
        PaperButton(if (busy) "Changing" else "Change", filled = true, enabled = !busy) {
            error = if (new.length < KeyFile.MIN_PASSPHRASE) "The new one is too short." else if (new != again) "The two are not the same." else ""
            if (error.isEmpty()) {
                busy = true
                scope.launch {
                    val e = withContext(Dispatchers.Default) { runCatching { model.vault.changePassphrase(old.toCharArray(), new.toCharArray()) }.exceptionOrNull() }
                    busy = false
                    if (e == null) { model.toast = "Passphrase changed"; onClose() } else error = if (e is WrongSecret) "The current passphrase is wrong." else "It was not changed (${e.javaClass.simpleName})."
                }
            }
        }
    }
}
