package com.pawnai.assistant.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Hosts the media session for [PlaybackHub]'s player: Media3 shows the playback notification and the
 * lock-screen controls, and keeps the service in the foreground while it plays. The hub binds it while
 * something plays. Music gets heart, shuffle and repeat; spoken audio gets jumps back and forward.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private data class Buttons(val music: Boolean, val spoken: Boolean, val liked: Boolean, val shuffle: Boolean, val repeat: RepeatMode)

    override fun onCreate() {
        super.onCreate()
        // Tapping the media card (shade, lock screen) opens the app on the Player page.
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, pawn.playback.sessionPlayer())
            .setId("pawn-playback")
            .setSessionActivity(open)
            .setBitmapLoader(CacheBitmapLoader(CoverBitmaps(pawn.covers, pawn.scope)))
            .setCallback(commands)
            .build()
        scope.launch {
            combine(pawn.playback.deck, pawn.likes.items) { deck, likes ->
                val entry = deck.current
                Buttons(entry?.music == true, entry?.resumes == true, entry != null && entry.itemId in likes, deck.queue.shuffle, deck.queue.repeat)
            }.distinctUntilChanged().collect { session?.setMediaButtonPreferences(layout(it)) }
        }
    }

    private fun layout(b: Buttons): List<CommandButton> = when {
        b.music -> listOf(
            button(if (b.liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED, if (b.liked) "Unlike" else "Like", LIKE),
            button(if (b.shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF, "Shuffle", SHUFFLE),
            button(
                when (b.repeat) {
                    RepeatMode.OFF -> CommandButton.ICON_REPEAT_OFF
                    RepeatMode.ALL -> CommandButton.ICON_REPEAT_ALL
                    RepeatMode.ONE -> CommandButton.ICON_REPEAT_ONE
                },
                "Repeat", REPEAT,
            ),
        )
        b.spoken -> listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15).setDisplayName("Back 15 seconds").setPlayerCommand(Player.COMMAND_SEEK_BACK)
                .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW).build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30).setDisplayName("Forward 30 seconds").setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW).build(),
        )
        else -> emptyList()
    }

    private fun button(icon: Int, name: String, action: String) =
        CommandButton.Builder(icon).setDisplayName(name).setSessionCommand(SessionCommand(action, Bundle.EMPTY)).setSlots(CommandButton.SLOT_OVERFLOW).build()

    private val commands = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .apply { for (a in listOf(LIKE, SHUFFLE, REPEAT)) add(SessionCommand(a, Bundle.EMPTY)) }.build(),
                )
                .build()

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            val hub = pawn.playback
            val deck = hub.deck.value
            pawn.scope.launch {
                when (customCommand.customAction) {
                    LIKE -> deck.current?.let { hub.like(!pawn.likes.has(it.itemId)) }
                    SHUFFLE -> hub.setShuffle(!deck.queue.shuffle)
                    REPEAT -> hub.setRepeat(deck.queue.repeat.next)
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        session?.release() // the player belongs to the hub
        session = null
        super.onDestroy()
    }

    private companion object {
        const val LIKE = "pawn.like"
        const val SHUFFLE = "pawn.shuffle"
        const val REPEAT = "pawn.repeat"
    }
}
