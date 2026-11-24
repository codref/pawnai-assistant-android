package com.pawnai.assistant

import android.app.Application
import com.pawnai.assistant.session.AssistantSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class PawnApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val brain by lazy { AssistantBrain(this) }
    val session by lazy { AssistantSession(this, brain, scope) }
}
