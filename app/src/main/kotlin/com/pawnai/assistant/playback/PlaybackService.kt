package com.pawnai.assistant.playback

import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.pawnai.assistant.PawnApp

/**
 * Hosts the media session for [PlaybackHub]'s player: Media3 shows the playback notification (play,
 * pause, skip) and lock-screen controls, and keeps the service in the foreground while it plays.
 * The hub binds it while something plays.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, (application as PawnApp).playback.player()).setId("pawn-playback").build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) stopSelf()
    }

    override fun onDestroy() {
        session?.release() // the player belongs to the hub
        session = null
        super.onDestroy()
    }
}
