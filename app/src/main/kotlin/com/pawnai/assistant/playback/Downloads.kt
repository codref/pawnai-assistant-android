package com.pawnai.assistant.playback

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.R
import com.pawnai.assistant.pawn
import com.pawnai.assistant.player.QueueEntry
import com.pawnai.assistant.player.QueueWire
import com.pawnai.assistant.sdk.Track
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** A library item kept on the phone, or on its way. [progress] from 0 to 1. */
data class Saved(val track: Track, val progress: Float, val done: Boolean, val failed: Boolean = false, val waiting: Boolean = false, val atMs: Long = 0)

/** Library items downloaded to play without a connection. Main thread, like the manager under it. */
@OptIn(UnstableApi::class)
class Downloads(private val app: AppContainer) {
    private val _items = MutableStateFlow<Map<String, Saved>>(emptyMap())
    /** By item id. */
    val items: StateFlow<Map<String, Saved>> = _items.asStateFlow()
    private var watch: Job? = null

    val manager: DownloadManager by lazy {
        DownloadManager(app, app.audioStore.database, app.audioStore.downloads, app.audioStore.server, Executors.newFixedThreadPool(2)).apply {
            maxParallelDownloads = 2
            requirements = requirements(app.playbackSettings.current.downloadOnWifiOnly)
            addListener(object : DownloadManager.Listener {
                override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                    finalException?.let { Log.w(TAG, "download ${download.request.id}: ${it.message}") }
                    put(download)
                    follow()
                }
                override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) { _items.value -= download.request.id }
                override fun onWaitingForRequirementsChanged(downloadManager: DownloadManager, waitingForRequirements: Boolean) = refresh()
            })
        }
    }

    /** What is there already. Called once, early. */
    fun load() {
        app.scope.launch(Dispatchers.Main) {
            val index = manager.downloadIndex
            val found = withContext(Dispatchers.IO) {
                runCatching { index.getDownloads().use { c -> buildList { while (c.moveToNext()) add(c.download) } } }.getOrDefault(emptyList())
            }
            _items.value = found.associate { it.request.id to saved(it) } + _items.value
            if (found.any { !it.isTerminalState }) resume()
        }
    }

    fun has(itemId: String): Boolean = _items.value[itemId]?.done == true

    fun add(tracks: List<Track>) {
        app.links.offer(tracks)
        for (t in tracks.distinctBy { it.itemId }) {
            if (t.itemId.isEmpty() || _items.value[t.itemId]?.let { it.done || !it.failed } == true) continue
            val request = DownloadRequest.Builder(t.itemId, MediaLinks.uri(t.itemId)).setData(encode(t)).build()
            runCatching { DownloadService.sendAddDownload(app, PawnDownloadService::class.java, request, /* foreground = */ true) }
                .onFailure { Log.w(TAG, "add ${t.itemId}: ${it.message}") }
        }
    }

    fun remove(itemIds: Collection<String>) = itemIds.forEach { manager.removeDownload(it) }

    fun setWifiOnly(on: Boolean) {
        app.playbackSettings.setDownloadOnWifiOnly(on)
        manager.requirements = requirements(on)
    }

    private fun resume() {
        manager.resumeDownloads()
        runCatching { DownloadService.start(app, PawnDownloadService::class.java) }
    }

    private fun requirements(wifiOnly: Boolean) = Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

    private fun put(d: Download) { _items.value += d.request.id to saved(d) }

    private fun refresh() = manager.currentDownloads.forEach(::put)

    /** Progress is not announced: look once a second while something is on its way. */
    private fun follow() {
        if (watch?.isActive == true) return
        watch = app.scope.launch(Dispatchers.Main) {
            while (manager.currentDownloads.isNotEmpty()) { refresh(); delay(1000) }
        }
    }

    private fun saved(d: Download) = Saved(
        track = decode(d.request.data) ?: Track(d.request.id, d.request.id, ""),
        progress = if (d.state == Download.STATE_COMPLETED) 1f else (d.percentDownloaded / 100f).coerceIn(0f, 1f),
        done = d.state == Download.STATE_COMPLETED,
        failed = d.state == Download.STATE_FAILED,
        waiting = d.state == Download.STATE_QUEUED && manager.isWaitingForRequirements,
        atMs = d.startTimeMs,
    )

    companion object {
        private const val TAG = "PawnDownloads"
        // The queue's own way of writing a track down: everything needed to show and play it offline.
        internal fun encode(t: Track): ByteArray = QueueWire.json(QueueEntry.of(t, t.itemId)).toString().toByteArray()
        internal fun decode(data: ByteArray): Track? = runCatching {
            QueueWire.entry(Json.parseToJsonElement(String(data)).jsonObject)?.track()
        }.getOrNull()
    }
}

/** Keeps downloads going while the app is away; Media3 starts and stops it. */
@OptIn(UnstableApi::class)
class PawnDownloadService : DownloadService(NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL, R.string.downloads_channel, 0) {
    private val notifications by lazy { DownloadNotificationHelper(this, CHANNEL) }

    override fun getDownloadManager(): DownloadManager = pawn.downloads.manager
    override fun getScheduler() = PlatformScheduler(this, JOB_ID)

    override fun getForegroundNotification(downloads: List<Download>, notMetRequirements: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return notifications.buildProgressNotification(this, android.R.drawable.stat_sys_download, open, null, downloads, notMetRequirements)
    }

    private companion object {
        const val NOTIFICATION_ID = 4711
        const val JOB_ID = 4711
        const val CHANNEL = "downloads"
    }
}
