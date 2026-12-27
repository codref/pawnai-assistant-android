package com.pawnai.assistant.session

import android.app.Activity
import android.os.Bundle
import com.pawnai.assistant.pawn

/** Invisible trampoline: starting the microphone service from a visible activity is always allowed. */
class SessionLauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AssistantService.start(this, pawn.language.prior())
        finish()
        overridePendingTransition(0, 0)
    }
}
