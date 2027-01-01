package com.pawnai.reader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawnai.reader.AppModel
import com.pawnai.reader.core.KeyFile
import com.pawnai.reader.core.PinLock
import com.pawnai.reader.ui.paper.CoverScene
import com.pawnai.reader.ui.paper.Cut
import com.pawnai.reader.ui.paper.Field
import com.pawnai.reader.ui.paper.Icon
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperButton
import com.pawnai.reader.ui.paper.PaperIcon
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.PaperType
import com.pawnai.reader.ui.paper.Sheet
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.brackets
import com.pawnai.reader.ui.paper.tap

/** What the panel shows when nobody is reading: it stays there without power, so it says nothing. */
@Composable
fun CoverPage(modifier: Modifier = Modifier, below: @Composable ColumnScope.() -> Unit = {}) {
    Column(modifier.fillMaxSize().background(Paper.Sheet).padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        PaperText("PAWN READER", PaperType.hero, Modifier.padding(top = Space.l), lines = 1, align = TextAlign.Center)
        CoverScene("pawn reader", Modifier.padding(vertical = Space.l).fillMaxWidth().weight(1f))
        below()
    }
}

@Composable
private fun GatePage(title: String, content: @Composable ColumnScope.() -> Unit) = CoverPage(Modifier.imePadding()) {
    Column(Modifier.widthIn(max = 460.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        PaperText(title.uppercase(), PaperType.title)
        content()
    }
}

@Composable
private fun Problem(text: String) {
    if (text.isNotEmpty()) Row(Modifier.fillMaxWidth().background(Paper.Ink, Cut).padding(horizontal = Space.l, vertical = Space.m)) { PaperText(text, invert = true) }
}

/** Two steps: the passphrase that encrypts, the PIN that unlocks. */
@Composable
fun SetupScreen(model: AppModel) {
    var step by remember { mutableStateOf(0) }
    var pass by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    if (step == 0) GatePage("Master passphrase") {
        PaperText("It encrypts everything this app stores. Nobody can recover it: if you forget it, erase the vault and sync again.", PaperType.body)
        Field(pass, { pass = it }, "Passphrase, ${KeyFile.MIN_PASSPHRASE} characters or more", secret = true, action = ImeAction.Next)
        Field(pass2, { pass2 = it }, "Again", secret = true)
        Problem(error)
        PaperButton("Next", Modifier.fillMaxWidth(), filled = true) {
            error = when {
                pass.length < KeyFile.MIN_PASSPHRASE -> "Too short. A few unrelated words are easy to remember and hard to guess."
                pass != pass2 -> "The two are not the same."
                else -> { step = 1; "" }
            }
        }
    } else GatePage("PIN") {
        PaperText("It unlocks the vault while the app is still in memory. After a restart, or ${PinLock.TRIES} wrong PINs, the passphrase is needed.", PaperType.body)
        Field(pin, { pin = it }, "PIN, ${PinLock.MIN_PIN} digits or more", secret = true, digits = true, action = ImeAction.Next)
        Field(pin2, { pin2 = it }, "Again", secret = true, digits = true)
        Problem(error.ifEmpty { model.gateError })
        PaperButton(if (model.busy) "Encrypting" else "Create the vault", Modifier.fillMaxWidth(), filled = true, enabled = !model.busy) {
            error = PinLock.problem(pin.toCharArray()) ?: if (pin != pin2) "The two are not the same." else ""
            if (error.isEmpty()) model.create(pass, pin)
        }
    }
}

@Composable
fun PassphraseScreen(model: AppModel) {
    var pass by remember { mutableStateOf("") }
    var erase by remember { mutableStateOf(false) }
    val open = { if (pass.isNotEmpty() && !model.busy) { model.unlock(pass); pass = "" } }
    Box {
        GatePage("Vault closed") {
            Field(pass, { pass = it }, "Master passphrase", secret = true, onDone = open)
            Problem(model.gateError)
            PaperButton(if (model.busy) "Opening" else "Open", Modifier.fillMaxWidth(), filled = true, enabled = !model.busy, onTap = open)
            if (model.vault.pinWorks) PaperButton("Use the PIN", Modifier.fillMaxWidth()) { model.usePassphrase(false) }
            PaperButton("Forgot it", Modifier.fillMaxWidth()) { erase = true }
        }
        if (erase) EraseSheet(model, "There is no way to recover the passphrase. Erasing removes every article and note from this device. Notes already synced are safe in Pawn; notes that were never synced are lost, and while the vault is closed their number cannot be read.") { erase = false }
    }
}

@Composable
fun EraseSheet(model: AppModel, text: String, onClose: () -> Unit) = Sheet("Erase the vault", onClose) {
    PaperText(text)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        PaperButton("Keep it", filled = true, onTap = onClose)
        PaperButton("Erase everything", icon = Icon.Trash) { onClose(); model.erase() }
    }
}

@Composable
fun PinScreen(model: AppModel) {
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(model.gateError) { if (model.gateError.isNotEmpty()) pin = "" }
    if (model.fingerOn && model.front) DisposableEffect(Unit) { model.listen(); onDispose { model.deaf() } }
    CoverPage {
        if (model.fingerOn || model.fingerNote.isNotEmpty()) Row(Modifier.padding(bottom = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            if (model.fingerOn) Box(Modifier.brackets(10).padding(Space.s)) { PaperIcon(Icon.Finger, size = 40.dp) }
            PaperText(model.fingerNote.ifEmpty { "Touch the sensor, or type the PIN" })
        }
        PaperText(if (model.busy) "OPENING" else model.gateError.ifEmpty { "LOCKED" }, PaperType.label, align = TextAlign.Center)
        Row(Modifier.padding(vertical = Space.m).height(18.dp), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            repeat(maxOf(pin.length, PinLock.MIN_PIN)) { Box(Modifier.size(16.dp).background(if (it < pin.length) Paper.Ink else Paper.Sheet).border(1.4.dp, Paper.Ink)) }
        }
        for (row in listOf("123", "456", "789", "<0>")) Row(horizontalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(bottom = Space.s)) {
            for (k in row) Box(
                Modifier.size(width = 104.dp, height = 60.dp).semantics { if (!k.isDigit()) contentDescription = if (k == '<') "Delete" else "Open" }.tap(when (k) { '<' -> "Delete"; '>' -> "Open"; else -> k.toString() }, enabled = !model.busy) {
                    when (k) { '<' -> pin = pin.dropLast(1); '>' -> if (pin.isNotEmpty()) model.unlockPin(pin); else -> if (pin.length < 16) pin += k }
                }.background(if (k == '>') Paper.Ink else Paper.Sheet, Cut).border(1.6.dp, Paper.Ink, Cut),
                contentAlignment = Alignment.Center,
            ) {
                when (k) { '<' -> PaperIcon(Icon.Back); '>' -> PaperIcon(Icon.Check, color = Paper.Sheet); else -> PaperText(k.toString(), PaperType.title) }
            }
        }
        PaperButton("Use the passphrase", Modifier.padding(top = Space.s), enabled = !model.busy) { model.usePassphrase(true) }
    }
}

/** Address and code from the portal, and the certificate to compare. */
@Composable
fun PairSheet(model: AppModel, onClose: () -> Unit) = Sheet("Pair with Pawn", onClose) {
    var address by remember { mutableStateOf(model.server) }
    var code by remember { mutableStateOf("") }
    var look by remember { mutableStateOf<AppModel.Look?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val seen = look
    LaunchedEffect(busy) {
        if (!busy) return@LaunchedEffect
        if (seen == null) model.look(address).let { if (it.error.isEmpty()) look = it else error = it.error }
        else model.pair(seen, code).let { if (it == null) onClose() else error = it }
        busy = false
    }
    if (seen == null) {
        PaperText("In the portal open Assistants, then Pair e-reader. It shows the address and a code.")
        Field(address, { address = it }, "Server address")
        Problem(error)
        PaperButton(if (busy) "Looking" else "Next", filled = true, enabled = !busy && address.isNotBlank()) { error = ""; busy = true }
    } else {
        when {
            seen.plain -> Column(Modifier.fillMaxWidth().brackets().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                PaperText("NOT ENCRYPTED ON THE WAY", PaperType.title)
                PaperText("This address uses plain http. Anyone on the network can read your articles, your notes and this reader's access token. Go on only on a network you trust.")
            }
            !seen.trusted -> Column(Modifier.fillMaxWidth().brackets().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                PaperText("COMPARE THE CERTIFICATE", PaperType.title)
                PaperText("The portal must show the same fingerprint. If it does not, stop: something else is answering.")
                PaperText(seen.fingerprint.chunked(2).chunked(8).joinToString("\n") { it.joinToString(":") }, PaperType.label)
            }
        }
        Field(code, { code = it.uppercase() }, "Code from the portal")
        Problem(error)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            PaperButton("Back", enabled = !busy) { look = null; error = "" }
            PaperButton(if (busy) "Pairing" else if (seen.trusted) "Pair" else if (seen.plain) "Pair anyway" else "They match: pair", filled = true, enabled = !busy && code.length >= 8) { error = ""; busy = true }
        }
    }
    Spacer(Modifier.height(Space.xs))
}
