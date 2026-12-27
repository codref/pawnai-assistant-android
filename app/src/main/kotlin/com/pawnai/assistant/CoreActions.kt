package com.pawnai.assistant

import android.content.Context
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.LanguageControl
import com.pawnai.assistant.session.AssistantService
import com.pawnai.assistant.session.SessionButton
import com.pawnai.assistant.ui.CoreAction
import com.pawnai.assistant.ui.cycleLang

/**
 * The core actions that work the same on the console and the assist overlay. Returns false for the
 * ones the caller handles itself (start, hands-free, chat, stage). [say] reads a line out when no
 * session is running (a running session speaks it into its own queue).
 */
fun AppContainer.runCommonCoreAction(context: Context, a: CoreAction, say: (String, Lang) -> Unit): Boolean {
    when (a) {
        CoreAction.NONE -> {}
        CoreAction.INTERRUPT -> session.button(SessionButton.TAP)
        CoreAction.END -> AssistantService.stop(context, "core long press")
        CoreAction.REPEAT -> {
            val last = brain.turns.value.lastOrNull { it.reply.isNotBlank() } ?: return true
            val lang = language.state.value.current
            if (session.running) session.announce(last.reply, lang) else say(last.reply, lang)
        }
        CoreAction.LANG_NEXT, CoreAction.LANG_PREV -> {
            val s = language.state.value
            val next = cycleLang(s.allowed, s.current, s.mode != LanguageControl.AUTO, forward = a == CoreAction.LANG_NEXT)
            language.setMode(next?.code ?: LanguageControl.AUTO)
        }
        else -> return false
    }
    return true
}
