package com.pawnai.assistant

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.pawnai.assistant.access.PhoneAccess
import com.pawnai.assistant.alerts.AlertDesk
import com.pawnai.assistant.audio.AudioRoutes
import com.pawnai.assistant.audio.SessionPrefs
import com.pawnai.assistant.bridge.AssistantLink
import com.pawnai.assistant.bridge.BridgeSettings
import com.pawnai.assistant.bridge.DeviceSession
import com.pawnai.assistant.bridge.PhoneBridge
import com.pawnai.assistant.llm.BrainSettings
import com.pawnai.assistant.phonebridge.PhoneBridgeClient
import com.pawnai.assistant.platform.AndroidTimerService
import com.pawnai.assistant.playback.AndroidMediaLibrary
import com.pawnai.assistant.playback.AudioStore
import com.pawnai.assistant.playback.Covers
import com.pawnai.assistant.playback.Downloads
import com.pawnai.assistant.playback.Likes
import com.pawnai.assistant.playback.MediaLinks
import com.pawnai.assistant.playback.PlaybackHub
import com.pawnai.assistant.playback.PlaybackSettings
import com.pawnai.assistant.recording.AmbientHost
import com.pawnai.assistant.recording.InsightsHost
import com.pawnai.assistant.recording.LiveTranscript
import com.pawnai.assistant.recording.RecorderHost
import com.pawnai.assistant.recording.RecorderSettings
import com.pawnai.assistant.sensors.SensorHost
import com.pawnai.assistant.session.AssistantSession
import com.pawnai.assistant.settings.LanguageSettings
import com.pawnai.assistant.settings.ServerHealth
import com.pawnai.assistant.settings.ServerSettings
import com.pawnai.assistant.voice.VoiceEngines
import com.pawnai.assistant.voice.VoiceSettings
import com.pawnai.assistant.widget.PlayerWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Everything that lives as long as the process, built on first use so a background upload or a
 * widget update does not start the whole assistant. Reach it from any Context with [pawn]. It is
 * itself a Context (the application's), so what it builds can use it as one.
 */
@OptIn(UnstableApi::class)
class AppContainer(application: Application) : ContextWrapper(application) {
    private val context: Context get() = applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val access by lazy { PhoneAccess(context) }
    val timers by lazy { AndroidTimerService(context) }
    /** pawn-server's address and token: one instance, so a change in Settings reaches everything. */
    val server by lazy { ServerSettings(context) }
    val brain by lazy { AssistantBrain(context) }
    val serverHealth by lazy { ServerHealth(server) }
    val voiceSettings by lazy { VoiceSettings(context) }
    val language by lazy { LanguageSettings(context) }
    val brainSettings by lazy { BrainSettings(context) }
    val voices by lazy { VoiceEngines(context, server) }
    val sessionPrefs by lazy { SessionPrefs(context) }
    val audioRoutes by lazy { AudioRoutes(context) }
    val session by lazy { AssistantSession(context, brain, scope) }
    val playbackSettings by lazy { PlaybackSettings(context) }
    val library by lazy { AndroidMediaLibrary(this) }
    val links by lazy { MediaLinks(device) }
    val audioStore by lazy { AudioStore(context, links, playbackSettings.current.cacheMb) }
    val downloads by lazy { Downloads(this) }
    val covers by lazy { Covers(context) }
    val likes by lazy { Likes(context, device) }
    val playback by lazy { PlaybackHub(this).also { PlayerWidget.follow(this) } }
    val recorderSettings by lazy { RecorderSettings(context) }
    val recorder by lazy { RecorderHost(this) }
    val ambient by lazy { AmbientHost(this) }
    val sensors by lazy { SensorHost(this) }
    val transcripts by lazy { LiveTranscript(this) }
    val insights by lazy { InsightsHost(this) }
    /** Reminders and call briefings this phone rings by itself. */
    val alerts by lazy { AlertDesk(this) }

    // Phone bridge: opt-in context for pawn-server.
    val bridgeSettings by lazy { BridgeSettings(context) }
    val bridgeClient by lazy { PhoneBridgeClient({ server.url }) }
    val device by lazy { DeviceSession(bridgeSettings, bridgeClient) }
    val bridge by lazy { PhoneBridge(context, bridgeSettings, bridgeClient, server) }
    // The same registration as one of the user's voice assistants: presence, wake clips, wake model.
    val link by lazy { AssistantLink(context, bridgeSettings, bridgeClient, scope) }
}

/** The app's services, from any Context (activity, service, receiver, worker). */
val Context.pawn: AppContainer get() = (applicationContext as PawnApp).container
