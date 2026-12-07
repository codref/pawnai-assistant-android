package com.pawnai.assistant.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.PawnApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Quick Settings tile: ambient listening on / off, and its state at a glance (listening, recording a
 * conversation, paused). Turning it on needs a microphone foreground service; when Android refuses that
 * from the tile, the app opens and turns it on from the foreground.
 */
class AmbientTileService : TileService() {
    private val app get() = application as PawnApp
    private var watch: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        watch = app.scope.launch(Dispatchers.Main) { app.ambient.on.collect { render() } }
        render()
    }

    override fun onStopListening() {
        watch?.cancel(); watch = null
        super.onStopListening()
    }

    override fun onClick() {
        val on = !app.ambient.on.value
        app.scope.launch(Dispatchers.Main) {
            val ok = runCatching { app.ambient.setEnabled(on) }.isSuccess
            if (!ok && on) openApp()
            render()
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val on = app.ambient.on.value
        val cur = if (on) app.ambient.monitor.current() else null
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Ambient"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = when {
            !on -> "off"
            app.ambient.monitor.snapshot.value.paused != null -> "paused"
            cur != null && cur.state != "discarded" -> "● recording"
            else -> "listening"
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_AMBIENT_ON, true)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }
}
