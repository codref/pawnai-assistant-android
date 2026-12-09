package com.pawnai.assistant

import android.app.Application
import com.pawnai.assistant.session.AssistantSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class PawnApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val access by lazy { com.pawnai.assistant.access.PhoneAccess(this) }
    val timers by lazy { com.pawnai.assistant.platform.AndroidTimerService(this) }
    val brain by lazy { AssistantBrain(this) }
    val serverHealth by lazy { com.pawnai.assistant.settings.ServerHealth(brain.server) }
    val voiceSettings by lazy { com.pawnai.assistant.voice.VoiceSettings(this) }
    val language by lazy { com.pawnai.assistant.settings.LanguageSettings(this) }
    val brainSettings by lazy { com.pawnai.assistant.llm.BrainSettings(this) }
    val voices by lazy { com.pawnai.assistant.voice.VoiceEngines(this, brain.server) }
    val sessionPrefs by lazy { com.pawnai.assistant.audio.SessionPrefs(this) }
    val audioRoutes by lazy { com.pawnai.assistant.audio.AudioRoutes(this) }
    val session by lazy { AssistantSession(this, brain, scope) }
    val playbackSettings by lazy { com.pawnai.assistant.playback.PlaybackSettings(this) }
    val playback by lazy { com.pawnai.assistant.playback.PlaybackHub(this) }
    val recorderSettings by lazy { com.pawnai.assistant.recording.RecorderSettings(this) }
    val recorder by lazy { com.pawnai.assistant.recording.RecorderHost(this) }
    val ambient by lazy { com.pawnai.assistant.recording.AmbientHost(this) }
    val sensors by lazy { com.pawnai.assistant.sensors.SensorHost(this) }
    val transcripts by lazy { com.pawnai.assistant.recording.LiveTranscript(this) }

    // Phone bridge (push half): opt-in context for pawn-server. Its own ServerSettings instance so a
    // background upload does not have to build the whole brain.
    val bridgeSettings by lazy { com.pawnai.assistant.bridge.BridgeSettings(this) }
    private val bridgeServer by lazy { com.pawnai.assistant.settings.ServerSettings(this) }
    val bridgeClient by lazy { com.pawnai.assistant.phonebridge.PhoneBridgeClient({ bridgeServer.url }) }
    val bridge by lazy { com.pawnai.assistant.bridge.PhoneBridge(this, bridgeSettings, bridgeClient, bridgeServer) }
    // The same registration as one of the user's voice assistants: presence, wake clips, wake model.
    val link by lazy { com.pawnai.assistant.bridge.AssistantLink(this, bridgeSettings, bridgeClient, scope) }

    override fun onCreate() {
        super.onCreate()
        // The recorder module (plain JVM) logs through this: upload, queue setup and publish lines under PawnRecorder.
        com.pawnai.assistant.recorder.RecorderLog.sink = com.pawnai.assistant.recorder.RecorderLog.Sink { level, msg, err ->
            when (level) {
                com.pawnai.assistant.recorder.RecorderLog.Level.INFO -> android.util.Log.i("PawnRecorder", msg, err)
                com.pawnai.assistant.recorder.RecorderLog.Level.WARN -> android.util.Log.w("PawnRecorder", msg, err)
                com.pawnai.assistant.recorder.RecorderLog.Level.ERROR -> android.util.Log.e("PawnRecorder", msg, err)
            }
        }
        // Eager timer store + fire announcements (also reschedules alarms after process start).
        timers
        com.pawnai.assistant.platform.TimerAlerts.start(this)
        // Collectors + periodic upload only when the user switched the bridge on (off by default).
        if (bridgeSettings.current.enabled) bridge.onAppStart()
        if (link.shareWakeClips || link.useServerModel) com.pawnai.assistant.bridge.WakeLinkWork.now(this)
    }
}
