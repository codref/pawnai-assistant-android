package com.pawnai.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import com.pawnai.reader.ui.BookScreen
import com.pawnai.reader.ui.CoverPage
import com.pawnai.reader.ui.DeviceScreen
import com.pawnai.reader.ui.DeviceState
import com.pawnai.reader.ui.HomeScreen
import com.pawnai.reader.ui.HomeState
import com.pawnai.reader.ui.MarksScreen
import com.pawnai.reader.ui.PassphraseScreen
import com.pawnai.reader.ui.PinScreen
import com.pawnai.reader.ui.ReaderScreen
import com.pawnai.reader.ui.SettingsScreen
import com.pawnai.reader.ui.SetupScreen
import com.pawnai.reader.ui.VaultScreen
import com.pawnai.reader.ui.VaultState
import com.pawnai.reader.ui.paper.Cut
import com.pawnai.reader.ui.paper.Paper
import com.pawnai.reader.ui.paper.PaperText
import com.pawnai.reader.ui.paper.Space
import com.pawnai.reader.ui.paper.tap
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val model get() = (application as ReaderApp).model

    /** Asleep means locked. */
    private val asleep = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = model.lock()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // No screenshots, no picture in the app switcher.
        if (!BuildConfig.SCREENSHOTS) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        registerReceiver(asleep, IntentFilter(Intent.ACTION_SCREEN_OFF))
        setContent { Root(model) }
    }

    override fun onDestroy() {
        unregisterReceiver(asleep)
        super.onDestroy()
    }

    override fun onPause() {
        // The last picture stays on the panel: make it the cover.
        model.covered = true
        model.front = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        model.front = true
        if (model.gate == Gate.OPEN) { model.covered = false; model.touched(); model.lookForBooks() }
    }

    override fun onUserInteraction() = model.touched()

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val by = when (e.keyCode) { KeyEvent.KEYCODE_PAGE_DOWN -> 1; KeyEvent.KEYCODE_PAGE_UP -> -1; else -> 0 }
        val turn = model.onTurn
        if (by == 0 || turn == null || model.gate != Gate.OPEN) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) turn(by)
        return true
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Root(model: AppModel) {
    val vault = remember { VaultState() }
    val home = remember { HomeState() }
    val device = remember { DeviceState() }
    // Our own idle lock must come before the device's sleep: it paints the cover, sleep would keep the page. And a
    // sleeping BOOX silences the narration.
    val view = LocalView.current
    view.keepScreenOn = (model.gate == Gate.OPEN && !model.covered) || model.narrator.playing
    // Keyboards must not learn from what is typed in here.
    InterceptPlatformTextInput(interceptor = { request, next ->
        next.startInputMethod(object : PlatformTextInputMethodRequest {
            override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                request.createInputConnection(outAttributes).also { outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        })
    }) {
        Box(Modifier.fillMaxSize().background(Paper.Sheet).safeDrawingPadding()) {
            when (model.gate) {
                Gate.SETUP -> SetupScreen(model)
                Gate.PASSPHRASE -> PassphraseScreen(model)
                Gate.PIN -> PinScreen(model)
                Gate.OPEN -> if (model.covered) CoverPage() else {
                    val s = model.screen
                    BackHandler(s != Screen.Vault || model.tab != Tab.HOME) { if (s == Screen.Vault) model.tab = Tab.HOME else model.go(Screen.Vault) }
                    when (s) {
                        Screen.Vault -> when (model.tab) {
                            Tab.HOME -> HomeScreen(model, home)
                            Tab.PAWN -> VaultScreen(model, vault)
                            Tab.DEVICE -> DeviceScreen(model, device)
                        }
                        is Screen.Book -> BookScreen(model, s)
                        is Screen.Reader -> ReaderScreen(model, s)
                        Screen.Marks -> MarksScreen(model)
                        Screen.Settings -> SettingsScreen(model)
                    }
                    if (model.toast.isNotEmpty()) {
                        LaunchedEffect(model.toast) { delay(5_000); model.toast = "" }
                        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = Space.xl * 3).tap("Close") { model.toast = "" }.background(Paper.Ink, Cut).padding(horizontal = Space.l, vertical = Space.m)) { PaperText(model.toast, invert = true) }
                    }
                }
            }
        }
    }
}
