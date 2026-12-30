package com.pawnai.reader.audio

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.pawnai.reader.core.VaultFiles
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Plays narrations straight from the vault. Goes on while the vault is locked: it holds the key for files only.
 * A BOOX silences every app when it goes to sleep (stop key, audio focus, no wake locks), so the activity keeps the
 * device awake while this plays.
 */
@OptIn(UnstableApi::class)
class PlayerService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val speech = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        val player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory { VaultSource() }))
            .setAudioAttributes(speech, true).setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_LOCAL).build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_IDLE) Speech.release() }
        })
        session = MediaSession.Builder(this, player).build()
    }

    /** Only this app steers it. */
    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? = session.takeIf { info.packageName == packageName || info.packageName == "com.android.systemui" }

    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        Speech.release()
        super.onDestroy()
    }
}

/** The open vault files while something plays. */
internal object Speech {
    @Volatile var files: VaultFiles? = null
    fun release() { files = null }
    fun uri(item: String, name: String): Uri = Uri.Builder().scheme("vault").authority(name).appendPath(item).build()
}

/** Reads an encrypted file for the player, piece by piece; nothing decrypted touches the disk. */
@OptIn(UnstableApi::class)
private class VaultSource : BaseDataSource(false) {
    private var channel: SeekableByteChannel? = null
    private var uri: Uri? = null
    private var left = 0L

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        val files = Speech.files ?: throw IOException("the vault is closed")
        val ch = files.channel(spec.uri.lastPathSegment!!, spec.uri.authority!!)
        channel = ch
        uri = spec.uri
        ch.position(spec.position)
        left = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else ch.size() - spec.position
        if (left < 0) throw IOException("past the end")
        transferStarted(spec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val into = ByteBuffer.wrap(buffer, offset, minOf(length.toLong(), left).toInt())
        var n = 0
        while (n == 0) n = channel!!.read(into)
        if (n < 0) return C.RESULT_END_OF_INPUT
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val was = channel
        channel = null
        uri = null
        if (was != null) { was.close(); transferEnded() }
    }
}
