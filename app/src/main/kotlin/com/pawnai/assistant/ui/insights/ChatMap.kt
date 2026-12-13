package com.pawnai.assistant.ui.insights

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.phonebridge.MapBlock
import com.pawnai.assistant.phonebridge.MapPoint
import com.pawnai.assistant.phonebridge.PlacesData
import com.pawnai.assistant.ui.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline

/**
 * A `pawn-block` map in a server answer: the block's points, plus the movement trace when the block
 * names this phone (fetched with the device token from pawn-server). The map is a picture, not a
 * widget, so the chat still scrolls over it; a tap opens the spot in a maps app.
 */
@Composable
fun ChatMap(block: MapBlock, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as PawnApp
    val density = LocalDensity.current.density
    var data by remember(block) { mutableStateOf<PlacesData?>(null) }
    var failed by remember(block) { mutableStateOf(false) }

    LaunchedEffect(block) {
        val s = app.bridgeSettings.current
        if (block.device == null || block.device != s.deviceId || !app.bridgeClient.configured) return@LaunchedEffect
        if (block.from == null && block.points.isNotEmpty()) return@LaunchedEffect // nothing to add but tiles
        data = withContext(Dispatchers.IO) {
            runCatching { app.bridgeClient.places(s.deviceId, app.bridgeSettings.deviceToken, block.from, block.to) }
                .onFailure { failed = true }.getOrNull()
        }
    }

    val pins = remember { PinsOverlay(density) }
    val track = remember { mutableListOf<Polyline>() }
    val view = remember {
        configureOsmdroid(context)
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(false)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            overlayManager.tilesOverlay.setColorFilter(DARK_TILES)
            overlayManager.tilesOverlay.loadingBackgroundColor = Pawn.Void.toArgb()
            isTilesScaledToDpi = true
            isClickable = false
            maxZoomLevel = 19.0
            controller.setZoom(13.0)
            overlays.add(pins)
        }
    }
    DisposableEffect(view) {
        view.onResume()
        onDispose { view.onPause(); view.onDetach() }
    }

    val shown = block.points.ifEmpty { data?.marks.orEmpty() }
    LaunchedEffect(data, shown) {
        data?.tileUrl?.takeIf { it != DEFAULT_TILES }?.let { view.setTileSource(TemplateTiles(it)) }
        view.overlays.removeAll(track)
        track.clear()
        data?.path?.forEach { seg ->
            if (seg.size < 2) return@forEach
            track += Polyline().apply {
                outlinePaint.color = Pawn.Cyan.copy(alpha = 0.8f).toArgb()
                outlinePaint.strokeWidth = 2.5f * density
                setPoints(seg.map { (lat, lon) -> GeoPoint(lat, lon) })
            }
        }
        view.overlays.addAll(0, track)
        pins.pins = shown.map { p ->
            if (p.kind == "parking") Pin(p.lat, p.lon, "P", Pawn.Amber.toArgb(), ring = true)
            else Pin(p.lat, p.lon, p.label ?: "◎", Pawn.Speak.toArgb(), ring = false)
        }
        frame(view, shown.map { it.lat to it.lon } + data?.path.orEmpty().flatten())
        view.invalidate()
    }

    Column(modifier) {
        block.title?.let { Text(it.uppercase(), color = Pawn.Muted, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 11.sp) }
        Box(
            Modifier.fillMaxWidth().height(180.dp).padding(top = 4.dp)
                .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 8.dp)).clipToBounds(),
        ) {
            AndroidView({ view }, Modifier.fillMaxSize())
            // On top of the map: takes taps, lets drags through to the list.
            Box(Modifier.fillMaxSize().clickable { openInMaps(context, shown.firstOrNull(), data) })
        }
        val foot = when {
            failed -> "Movement unavailable"
            data != null && (data!!.distanceM > 0 || data!!.steps > 0) ->
                listOfNotNull(
                    data!!.distanceM.takeIf { it > 0 }?.let { if (it >= 1000) "%.1f km".format(it / 1000.0) else "$it m" },
                    data!!.steps.takeIf { it > 0 }?.let { "$it steps" },
                ).joinToString(" · ")
            else -> null
        }
        foot?.let { Text(it, color = Pawn.Muted, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 11.sp) }
    }
}

private const val DEFAULT_TILES = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"

private fun frame(view: MapView, pts: List<Pair<Double, Double>>) {
    if (pts.isEmpty()) return
    val apply = {
        if (pts.size == 1 || pts.all { it == pts[0] }) {
            view.controller.setZoom(16.0)
            view.controller.setCenter(GeoPoint(pts[0].first, pts[0].second))
        } else {
            val pad = 0.001
            view.zoomToBoundingBox(
                BoundingBox(pts.maxOf { it.first } + pad, pts.maxOf { it.second } + pad, pts.minOf { it.first } - pad, pts.minOf { it.second } - pad),
                false, 32,
            )
        }
    }
    if (view.width > 0 && view.height > 0) apply() else view.addOnFirstLayoutListener { _, _, _, _, _ -> apply() }
}

private fun openInMaps(context: android.content.Context, point: MapPoint?, data: PlacesData?) {
    val (lat, lon) = point?.let { it.lat to it.lon } ?: data?.path?.lastOrNull()?.lastOrNull() ?: return
    val label = Uri.encode(point?.label ?: "Pawn")
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($label)")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** A `{z}/{x}/{y}` (optionally `{s}`) tile URL template from the server's `devices.map_tile_url`. */
private class TemplateTiles(private val template: String) :
    OnlineTileSourceBase("pawn-" + template.hashCode(), 0, 19, 256, "", arrayOf(template), "") {
    override fun getTileURLString(index: Long): String = template
        .replace("{s}", "a")
        .replace("{z}", MapTileIndex.getZoom(index).toString())
        .replace("{x}", MapTileIndex.getX(index).toString())
        .replace("{y}", MapTileIndex.getY(index).toString())
}
