package com.pawnai.assistant.ui.insights

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.PawnApp
import com.pawnai.assistant.sdk.StatsRange
import com.pawnai.assistant.sensors.Analytics
import com.pawnai.assistant.sensors.Insights
import com.pawnai.assistant.sensors.Mark
import com.pawnai.assistant.sensors.MarkKind
import com.pawnai.assistant.sensors.Motion
import com.pawnai.assistant.sensors.Place
import com.pawnai.assistant.ui.HudCard
import com.pawnai.assistant.ui.HudChip
import com.pawnai.assistant.ui.HudLabel
import com.pawnai.assistant.ui.Pawn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.sqrt

private enum class Span(val label: String, val stats: StatsRange?) {
    DAY("TODAY", StatsRange.TODAY), WEEK("7 DAYS", StatsRange.WEEK), MONTH("30 DAYS", StatsRange.MONTH), ALL("ALL", null)
}

private class Loaded(val span: Span, val insights: Insights, val marks: List<Mark>, val track: List<GeoPoint>)

/**
 * Places: a dark map with the time-spent heatmap, top places and marks, then the statistics (totals,
 * when you move by hour × weekday, distance and steps per day, motion split, top places).
 */
@Composable
fun InsightsScreen(app: PawnApp, onSettings: () -> Unit) {
    val host = app.sensors
    val prefs by host.settings.collectAsStateWithLifecycle()
    val marksVersion by host.marksVersion.collectAsStateWithLifecycle()
    var span by remember { mutableStateOf(Span.WEEK) }
    var data by remember { mutableStateOf<Loaded?>(null) }
    var loading by remember { mutableStateOf(true) }
    var map by remember { mutableStateOf<MapView?>(null) }
    val names = remember { mutableStateMapOf<Int, String>() }

    LaunchedEffect(span, marksVersion) {
        loading = true
        val (from, to) = span.stats?.let { host.bounds(it) } ?: (0L to System.currentTimeMillis())
        val rows = withContext(Dispatchers.IO) { host.store.samples(from, to) }
        val marks = withContext(Dispatchers.IO) { host.marks() }
        data = withContext(Dispatchers.Default) {
            val ins = Analytics.insights(rows, from, to, cellM = if (span == Span.DAY) 60.0 else 150.0)
            // The day's path as a line (thinned to ~1500 points); longer spans read better as heat only.
            val track = if (span != Span.DAY) emptyList() else rows
                .filter { it.hasFix && (it.accuracyM ?: 0f) <= Analytics.MAX_ACCURACY_M }
                .let { f -> val step = (f.size / 1500).coerceAtLeast(1); f.filterIndexed { i, _ -> i % step == 0 } }
                .map { GeoPoint(it.lat!!, it.lon!!) }
            Loaded(span, ins, marks, track)
        }
        names.clear()
        loading = false
    }
    // Names for the top places: a named mark nearby, "home", or the street (geocoded once, cached).
    LaunchedEffect(data) {
        val d = data ?: return@LaunchedEffect
        for (p in d.insights.places.take(5)) {
            names[p.id] = host.nameNear(p.lat, p.lon, d.marks) ?: if (p === d.insights.home) "home" else host.addressOf(p.lat, p.lon) ?: continue
        }
    }

    Column(Modifier.fillMaxSize().background(Pawn.Void)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (s in Span.entries) {
                HudChip(s.label, Pawn.Cyan, filled = span == s) { span = s }
                Spacer(Modifier.width(6.dp))
            }
            Spacer(Modifier.weight(1f))
            HudChip("⚙", Pawn.Muted, onClick = onSettings)
        }
        Box(Modifier.fillMaxWidth().height(300.dp).clipToBounds()) {
            InsightsMap(data, names) { map = it }
            val d = data
            val note = when {
                loading && d == null -> "loading…"
                d != null && d.insights.fixes == 0 -> if (prefs.enabled) "no positions logged in this range yet" else "sensor recording is off"
                else -> null
            }
            note?.let {
                Text(
                    it, color = Pawn.Muted, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.Center).background(Pawn.Panel).padding(8.dp),
                )
            }
        }
        val d = data ?: return@Column
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Totals(d.insights)
            Pattern(d.insights)
            if (d.insights.days.size >= 2) Daily(d.insights)
            MotionSplit(d.insights)
            TopPlaces(d.insights, names) { p -> map?.controller?.animateTo(GeoPoint(p.lat, p.lon), 16.0, 600L) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// -- map

@Composable
private fun InsightsMap(data: Loaded?, names: Map<Int, String>, onMap: (MapView) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val heat = remember { HeatmapOverlay() }
    val pins = remember { PinsOverlay(density) }
    val track = remember {
        Polyline().apply { outlinePaint.color = Pawn.Cyan.copy(alpha = 0.7f).toArgb(); outlinePaint.strokeWidth = 2.5f * density }
    }
    val view = remember {
        configureOsmdroid(context)
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            overlayManager.tilesOverlay.setColorFilter(DARK_TILES)
            overlayManager.tilesOverlay.loadingBackgroundColor = Pawn.Void.toArgb()
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
            controller.setZoom(13.0)
            overlays.add(heat)
            overlays.add(track)
            overlays.add(pins)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        onMap(view)
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        view.onResume()
        onDispose { lifecycle.removeObserver(obs); view.onPause(); view.onDetach() }
    }
    LaunchedEffect(data, names.toMap()) {
        val d = data ?: return@LaunchedEffect
        heat.cells = d.insights.heat
        heat.cellM = d.insights.heatCellM
        track.setPoints(d.track)
        pins.pins = buildList {
            d.insights.places.take(5).forEach { p ->
                add(Pin(p.lat, p.lon, if (p === d.insights.home) "⌂" else "${p.id + 1}", Pawn.Cyan.toArgb(), ring = true))
            }
            val parking = d.marks.firstOrNull { it.kind == MarkKind.PARKING }
            parking?.let { add(Pin(it.lat, it.lon, "P", Pawn.Amber.toArgb(), ring = true)) }
            d.marks.filter { it.kind == MarkKind.PLACE }.forEach { add(Pin(it.lat, it.lon, it.label ?: "◎", Pawn.Speak.toArgb(), ring = false)) }
        }
        fit(view, d)
        view.invalidate()
    }
    AndroidView({ view }, Modifier.fillMaxSize().clipToBounds())
}

/** Frame the heat (or, with no data, the last parking spot). Waits for the first layout when needed. */
private fun fit(view: MapView, d: Loaded) {
    val pts = d.insights.heat.map { it.lat to it.lon }.ifEmpty { d.marks.take(1).map { it.lat to it.lon } }
    if (pts.isEmpty()) return
    val apply = {
        if (pts.size == 1) {
            view.controller.setZoom(16.0)
            view.controller.setCenter(GeoPoint(pts[0].first, pts[0].second))
        } else {
            val pad = 0.002
            val box = BoundingBox(
                pts.maxOf { it.first } + pad, pts.maxOf { it.second } + pad, pts.minOf { it.first } - pad, pts.minOf { it.second } - pad,
            )
            view.zoomToBoundingBox(box, false, 48)
        }
    }
    if (view.width > 0 && view.height > 0) apply() else view.addOnFirstLayoutListener { _, _, _, _, _ -> apply() }
}

/** OSM tiles inverted to greyscale and tinted cyan, so the map sits in the dark HUD and the heat stands out. */
internal val DARK_TILES = run {
    val k = floatArrayOf(0.55f, 0.8f, 0.9f)
    fun row(c: Float) = floatArrayOf(-0.3f * c, -0.59f * c, -0.11f * c, 0f, 255f * c)
    android.graphics.ColorMatrixColorFilter(
        android.graphics.ColorMatrix(row(k[0]) + row(k[1]) + row(k[2]) + floatArrayOf(0f, 0f, 0f, 1f, 0f)),
    )
}

/** osmdroid: our package as user agent (OSM tile policy), tiles cached under cacheDir. */
internal fun configureOsmdroid(context: Context) {
    val cfg = Configuration.getInstance()
    cfg.load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
    cfg.userAgentValue = context.packageName
    val base = File(context.cacheDir, "osmdroid")
    cfg.osmdroidBasePath = base
    cfg.osmdroidTileCache = File(base, "tiles")
}

// -- stats panels

@Composable
private fun Totals(r: Insights) {
    HudCard(Pawn.Cyan, Modifier.padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Big(km(r.distanceM), "distance", Modifier.weight(1f))
            Big(if (r.steps > 0) "%,d".format(r.steps) else "—", "steps", Modifier.weight(1f))
            Big(hm(r.walkingMs), "on foot", Modifier.weight(1f))
            Big(hm(r.vehicleMs), "vehicle", Modifier.weight(1f))
        }
        Text(
            "${r.samples} samples · ${r.fixes} fixes · ${hm(r.loggedMs)} logged" + (r.home?.let { " · home found" } ?: ""),
            color = Pawn.Muted, fontSize = 11.sp, fontFamily = com.pawnai.assistant.ui.PawnMono,
        )
    }
}

@Composable
private fun Big(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, color = Pawn.Text, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 18.sp)
        HudLabel(label, size = 9.sp)
    }
}

/** Hour × weekday: when you move, or when you are away from home. */
@Composable
private fun Pattern(r: Insights) {
    var awayMode by remember { mutableStateOf(false) }
    val m = if (awayMode) r.away ?: r.moving else r.moving
    HudCard(Pawn.Think, Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel(if (awayMode) "away from home" else "when you move", color = Pawn.Think, modifier = Modifier.weight(1f))
            HudChip("MOVING", Pawn.Think, filled = !awayMode) { awayMode = false }
            if (r.away != null) {
                Spacer(Modifier.width(6.dp))
                HudChip("AWAY", Pawn.Think, filled = awayMode) { awayMode = true }
            }
        }
        Spacer(Modifier.height(6.dp))
        val max = m.maxOf { row -> row.max() }.coerceAtLeast(1)
        val days = DayOfWeek.entries.map { it.getDisplayName(TextStyle.NARROW, Locale.getDefault()) }
        Row {
            Column(Modifier.width(14.dp)) {
                days.forEach { Text(it, color = Pawn.Muted, fontSize = 9.sp, fontFamily = com.pawnai.assistant.ui.PawnMono, modifier = Modifier.height(14.dp)) }
            }
            Canvas(Modifier.weight(1f).height(14.dp * 7)) {
                val cw = size.width / 24f
                val ch = size.height / 7f
                for (d in 0 until 7) for (h in 0 until 24) {
                    val v = m[d][h]
                    val a = if (v == 0L) 0.06f else (0.15f + 0.85f * sqrt(v.toFloat() / max))
                    drawRoundRect(
                        Pawn.Think.copy(alpha = a), Offset(h * cw + 1, d * ch + 1), Size(cw - 2, ch - 2), CornerRadius(2f),
                    )
                }
            }
        }
        Row(Modifier.padding(start = 14.dp)) {
            for (h in listOf("0", "6", "12", "18", "24")) {
                Text(h, color = Pawn.Muted, fontSize = 9.sp, fontFamily = com.pawnai.assistant.ui.PawnMono, modifier = Modifier.weight(1f))
            }
        }
        val busiest = (0 until 7).flatMap { d -> (0 until 24).map { h -> Triple(d, h, m[d][h]) } }.maxByOrNull { it.third }
        if (busiest != null && busiest.third > 0) {
            Text(
                "peak: ${DayOfWeek.of(busiest.first + 1).getDisplayName(TextStyle.FULL, Locale.getDefault())} " +
                    "${busiest.second}:00–${busiest.second + 1}:00",
                color = Pawn.Muted, fontSize = 11.sp,
            )
        }
    }
}

/** Distance and steps per day as bars. */
@Composable
private fun Daily(r: Insights) {
    HudCard(Pawn.Speak, Modifier.padding(top = 8.dp)) {
        val days = r.days
        val maxD = days.maxOf { it.distanceM }.coerceAtLeast(1.0)
        val maxS = days.maxOf { it.steps }.coerceAtLeast(1)
        Row {
            HudLabel("distance / day", color = Pawn.Speak, modifier = Modifier.weight(1f))
            Text("max ${km(maxD)}", color = Pawn.Muted, fontSize = 11.sp, fontFamily = com.pawnai.assistant.ui.PawnMono)
        }
        Bars(days.map { (it.distanceM / maxD).toFloat() }, Pawn.Speak)
        if (days.any { it.steps > 0 }) {
            Row(Modifier.padding(top = 6.dp)) {
                HudLabel("steps / day", color = Pawn.Cyan, modifier = Modifier.weight(1f))
                Text("max %,d".format(maxS), color = Pawn.Muted, fontSize = 11.sp, fontFamily = com.pawnai.assistant.ui.PawnMono)
            }
            Bars(days.map { it.steps.toFloat() / maxS }, Pawn.Cyan)
        }
        Row {
            Text(days.first().day.toString(), color = Pawn.Muted, fontSize = 9.sp, fontFamily = com.pawnai.assistant.ui.PawnMono, modifier = Modifier.weight(1f))
            Text(days.last().day.toString(), color = Pawn.Muted, fontSize = 9.sp, fontFamily = com.pawnai.assistant.ui.PawnMono)
        }
    }
}

@Composable
private fun Bars(values: List<Float>, color: Color) {
    Canvas(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 2.dp)) {
        val n = values.size
        val slot = size.width / n
        val gap = (slot * 0.2f).coerceAtMost(4f)
        drawLine(color.copy(alpha = 0.25f), Offset(0f, size.height), Offset(size.width, size.height), 1f)
        values.forEachIndexed { i, v ->
            val h = (v.coerceIn(0f, 1f) * size.height).coerceAtLeast(if (v > 0) 2f else 0f)
            drawRect(color.copy(alpha = 0.8f), Offset(i * slot + gap / 2, size.height - h), Size(slot - gap, h))
        }
    }
}

/** Still / walking / vehicle / unknown as one stacked bar. */
@Composable
private fun MotionSplit(r: Insights) {
    val total = r.loggedMs.coerceAtLeast(1)
    val parts = listOf(
        Triple(Motion.STILL, Pawn.CyanDim, "still"), Triple(Motion.WALKING, Pawn.Speak, "walking"),
        Triple(Motion.VEHICLE, Pawn.Think, "vehicle"), Triple(Motion.UNKNOWN, Pawn.Muted, "unknown"),
    ).map { (m, c, l) -> Triple(r.motionMs[m] ?: 0L, c, l) }.filter { it.first > 0 }
    if (parts.isEmpty()) return
    HudCard(Pawn.CyanDim, Modifier.padding(top = 8.dp)) {
        HudLabel("motion", color = Pawn.Cyan)
        Canvas(Modifier.fillMaxWidth().height(12.dp).padding(vertical = 2.dp)) {
            var x = 0f
            for ((ms, c, _) in parts) {
                val w = size.width * ms / total
                drawRect(c, Offset(x, 0f), Size(w, size.height))
                x += w
            }
        }
        Text(
            parts.joinToString("  ") { (ms, _, l) -> "$l ${(100 * ms / total)}%" },
            color = Pawn.Muted, fontSize = 11.sp, fontFamily = com.pawnai.assistant.ui.PawnMono,
        )
    }
}

@Composable
private fun TopPlaces(r: Insights, names: Map<Int, String>, onPick: (Place) -> Unit) {
    if (r.places.isEmpty()) return
    HudCard(Pawn.Amber, Modifier.padding(top = 8.dp)) {
        HudLabel("where your time goes", color = Pawn.Amber)
        val total = r.places.sumOf { it.dwellMs }.coerceAtLeast(1)
        for (p in r.places.take(5)) {
            Column(Modifier.fillMaxWidth().clickable { onPick(p) }.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (if (p === r.home) "⌂ " else "${p.id + 1}. ") + (names[p.id] ?: "%.4f, %.4f".format(Locale.ROOT, p.lat, p.lon)),
                        color = Pawn.Text, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f),
                    )
                    Text(hm(p.dwellMs), color = Pawn.Amber, fontFamily = com.pawnai.assistant.ui.PawnMono, fontSize = 12.sp)
                }
                Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                    drawRect(Pawn.Amber.copy(alpha = 0.7f), Offset.Zero, Size(size.width * p.dwellMs / total, size.height))
                }
                Text(
                    listOfNotNull(
                        "${p.visits} visit" + if (p.visits == 1) "" else "s",
                        p.usualArrivalMin?.let { "usually arrive %d:%02d".format(it / 60, it % 60) },
                    ).joinToString(" · "),
                    color = Pawn.Muted, fontSize = 11.sp,
                )
            }
        }
    }
}

private fun km(m: Double) = if (m < 1000) "${m.toInt()} m" else "%.1f km".format(m / 1000)

private fun hm(ms: Long): String {
    val min = ms / 60_000
    return if (min < 60) "${min}m" else "${min / 60}h ${"%02d".format(min % 60)}"
}
