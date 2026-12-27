package com.pawnai.assistant.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.audio.AudioTestState
import com.pawnai.assistant.audio.AudioTestState.Phase
import com.pawnai.assistant.audio.AudioTester
import com.pawnai.assistant.audio.SessionPrefs
import com.pawnai.assistant.audio.TestRoute
import com.pawnai.assistant.audio.TestSource
import com.pawnai.assistant.sdk.Lang

private const val MIN_DB = -60f

/** Diagnostics › Audio test: record through a chosen route, watch the levels, read the transcript, play it back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioTestPanel(app: AppContainer) {
    val scope = rememberCoroutineScope()
    val tester = remember { AudioTester(app, scope) }
    val s by tester.state.collectAsState()
    val headset by app.audioRoutes.headset.collectAsState()
    var route by rememberSaveable { mutableStateOf(TestRoute.SESSION) }
    var source by rememberSaveable { mutableStateOf(TestSource.ROUTE) }
    var effects by rememberSaveable { mutableStateOf(true) }
    var lang by rememberSaveable { mutableStateOf(Lang.IT) }
    val micGranted = LocalContext.current.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    Column(
        Modifier.fillMaxWidth()
            .background(Pawn.Panel, CutCornerShape(topEnd = 12.dp))
            .border(1.dp, Pawn.CyanDim, CutCornerShape(topEnd = 12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("AUDIO TEST", color = Pawn.Cyan, fontFamily = PawnMono, letterSpacing = 3.sp)
        Text(
            "Headset: " + (headset?.label ?: "none connected"),
            color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp,
        )

        Label("Route")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TestRoute.entries.forEach { r ->
                FilterChip(
                    selected = route == r, onClick = { route = r }, enabled = !s.busy && (r != TestRoute.HEADSET_MIC || headset?.hasMic == true),
                    label = { Text(r.label, fontSize = 12.sp) },
                )
            }
        }
        Label("Capture source")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TestSource.entries.forEach { src ->
                FilterChip(selected = source == src, onClick = { source = src }, enabled = !s.busy, label = { Text(src.label, fontSize = 11.sp) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = effects, onCheckedChange = { effects = it }, enabled = !s.busy)
            Text("echo canceller / noise suppressor", color = Pawn.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
            listOf(Lang.IT, Lang.EN).forEach { l ->
                FilterChip(selected = lang == l, onClick = { lang = l }, enabled = !s.busy, label = { Text(l.code.uppercase(), fontSize = 11.sp) })
            }
        }

        HeadsetGain(app, s)

        val dump by app.sessionPrefs.dump.collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = dump, onCheckedChange = app.sessionPrefs::setDump)
            Text("keep the last minute of each voice session on the phone (session_last.wav)", color = Pawn.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val recording = s.phase == Phase.RECORDING || s.phase == Phase.STARTING
            Button(
                onClick = { if (recording) tester.stop() else tester.record(route, source, effects, lang) },
                enabled = micGranted && (recording || !s.busy),
                colors = ButtonDefaults.buttonColors(containerColor = if (recording) Pawn.Fault else Pawn.Cyan, contentColor = Pawn.Void),
            ) { Text(if (recording) "■ STOP" else "● RECORD") }
            OutlinedButton(
                onClick = { if (s.phase == Phase.PLAYING) tester.stop() else tester.play() },
                enabled = (s.phase == Phase.PLAYING) || (!s.busy && tester.hasRecording()),
            ) { Text(if (s.phase == Phase.PLAYING) "■ STOP" else "▶ PLAY BACK") }
        }
        if (!micGranted) Text("Microphone permission not granted.", color = Pawn.Fault, fontSize = 12.sp)
        s.error?.let { Text(it, color = Pawn.Fault, fontSize = 12.sp) }
        Text(phaseText(s), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp)

        // Where the sound comes from and goes to: the active side is lit.
        SourceBadge("MIC", s.input.ifEmpty { "—" }, s.inputIsHeadset, lit = s.phase == Phase.RECORDING)
        SourceBadge("OUT", s.output.ifEmpty { "—" }, s.outputIsHeadset, lit = s.phase == Phase.PLAYING)
        if (s.route.isNotEmpty()) {
            Mono(
                "route ${s.route}\nsource ${s.source} · effects ${s.effects.ifEmpty { "—" }}" +
                    when (s.linkMs) { -1L -> ""; -2L -> " · call link FAILED"; else -> " · call link up in ${s.linkMs} ms" },
            )
        }

        VuMeter(s)
        LevelHistory(s.history, s.noiseFloorDb)
        Stats(s)

        if (s.partial.isNotBlank() || s.transcript != null) {
            Label("Transcript")
            val text = s.transcript?.ifBlank { "(nothing recognized)" } ?: s.partial
            Text(
                text, color = if (s.transcript != null) Pawn.Speak else Pawn.Text, fontSize = 15.sp,
                modifier = Modifier.fillMaxWidth().background(Pawn.Void, RoundedCornerShape(4.dp)).padding(8.dp),
            )
            if (s.sttMs >= 0 && s.transcript != null) Mono("final result ${s.sttMs} ms after stop")
        }
        s.suggestedGainDb?.let { g ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Suggested headset mic gain: +%.0f dB".format(g), color = Pawn.Amber, fontSize = 13.sp, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { app.sessionPrefs.setHeadsetMicGainDb(g) }) { Text("APPLY") }
            }
        }
        if (s.hints.isNotEmpty()) {
            Label("Diagnosis")
            s.hints.forEach { h ->
                Text("• $h", color = if (h == "Looks healthy.") Pawn.Speak else Pawn.Amber, fontSize = 12.sp)
            }
        }
        s.wavPath?.let { Mono("saved: $it") }
    }
}

/** The headset mic boost: used by sessions too, adjustable live while recording. */
@Composable
private fun HeadsetGain(app: AppContainer, s: AudioTestState) {
    val gain by app.sessionPrefs.headsetMicGainDb.collectAsState()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Headset mic gain")
            Text(
                "  +%.0f dB".format(gain) + if (s.phase == Phase.RECORDING && !s.headsetMic) " · not applied (phone mic)" else "",
                color = if (gain > 0f) Pawn.Cyan else Pawn.Text, fontFamily = PawnMono, fontSize = 11.sp,
            )
        }
        Slider(
            value = gain, onValueChange = { app.sessionPrefs.setHeadsetMicGainDb(Math.round(it).toFloat()) },
            valueRange = 0f..SessionPrefs.MAX_GAIN_DB, steps = SessionPrefs.MAX_GAIN_DB.toInt() - 1,
        )
        Text(
            "Digital boost for the headset's own mic, in sessions and here. Raise it until your normal voice reaches about −20 dBFS on the meter, without touching red.",
            color = Pawn.Muted, fontSize = 11.sp,
        )
    }
}

private fun phaseText(s: AudioTestState) = when (s.phase) {
    Phase.IDLE -> if (s.durationMs > 0) "recorded %.1f s".format(s.durationMs / 1000f) else "ready · records up to 15 s"
    Phase.STARTING -> "opening route…"
    Phase.RECORDING -> "recording %.1f s · speak normally".format(s.durationMs / 1000f)
    Phase.TRANSCRIBING -> "transcribing…"
    Phase.PLAYING -> "playing back what Pawn heard"
}

@Composable
private fun Label(t: String) =
    Text(t.uppercase(), color = Pawn.Muted, fontFamily = PawnMono, fontSize = 10.sp, letterSpacing = 2.sp)

@Composable
private fun Mono(t: String) = Text(t, color = Pawn.Text, fontFamily = PawnMono, fontSize = 11.sp)

@Composable
private fun SourceBadge(tag: String, device: String, headset: Boolean, lit: Boolean) {
    val accent = if (headset) Pawn.Cyan else Pawn.Amber
    Row(
        Modifier.fillMaxWidth()
            .background(if (lit) accent.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(4.dp))
            .border(1.dp, if (lit) accent else Pawn.CyanDim, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            tag, color = Pawn.Void, fontFamily = PawnMono, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(if (lit) accent else Pawn.Muted, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Text(if (headset) "HEADSET" else "PHONE", color = accent, fontFamily = PawnMono, fontSize = 11.sp, modifier = Modifier.width(62.dp))
        Text(device, color = Pawn.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
    }
}

private fun frac(db: Float) = ((db - MIN_DB) / -MIN_DB).coerceIn(0f, 1f)
private fun levelColor(db: Float) = when { db > -3f -> Pawn.Fault; db > -12f -> Pawn.Amber; else -> Pawn.Speak }

/** RMS bar, peak tick (hold), noise floor tick; scale −60…0 dBFS. */
@Composable
private fun VuMeter(s: AudioTestState) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Label("Level")
            Text(
                if (s.phase == Phase.RECORDING) "  rms %.0f · peak %.0f dBFS".format(s.rmsDb, s.peakDb) else "",
                color = Pawn.Text, fontFamily = PawnMono, fontSize = 10.sp,
            )
        }
        Canvas(Modifier.fillMaxWidth().height(22.dp).background(Pawn.Void, RoundedCornerShape(3.dp))) {
            val w = size.width
            val h = size.height
            // Segmented bar.
            val segs = 40
            val gap = 2f
            val segW = (w - gap * (segs - 1)) / segs
            val lit = frac(s.rmsDb) * segs
            for (i in 0 until segs) {
                val db = MIN_DB + (i + 0.5f) / segs * -MIN_DB
                val c = levelColor(db)
                drawRect(
                    if (i < lit) c else c.copy(alpha = 0.10f),
                    topLeft = Offset(i * (segW + gap), 3f), size = Size(segW, h - 6f),
                )
            }
            if (s.peakHoldDb > MIN_DB) {
                val x = frac(s.peakHoldDb) * w
                drawRect(levelColor(s.peakHoldDb), topLeft = Offset((x - 2f).coerceAtLeast(0f), 0f), size = Size(4f, h))
            }
            if (s.noiseFloorDb > MIN_DB) {
                val x = frac(s.noiseFloorDb) * w
                drawRect(Pawn.Muted, topLeft = Offset(x - 1f, h - 4f), size = Size(2f, 4f))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("-60", "-48", "-36", "-24", "-12", "0").forEach {
                Text(it, color = Pawn.Muted, fontFamily = PawnMono, fontSize = 9.sp)
            }
        }
    }
}

/** The last 5 s of frame levels: dropouts show as holes, the noise floor as a dashed line. */
@Composable
private fun LevelHistory(history: List<Float>, floor: Float) {
    Canvas(Modifier.fillMaxWidth().height(48.dp).background(Pawn.Void, RoundedCornerShape(3.dp))) {
        val n = AudioTester.HISTORY
        val bw = size.width / n
        val offset = n - history.size
        history.forEachIndexed { i, db ->
            val bh = frac(db) * size.height
            val x = (offset + i) * bw
            if (db < -110f) drawRect(Pawn.Fault, topLeft = Offset(x, size.height - 3f), size = Size(bw, 3f))
            else drawRect(levelColor(db), topLeft = Offset(x, size.height - bh), size = Size((bw - 1f).coerceAtLeast(1f), bh))
        }
        if (floor > MIN_DB && history.isNotEmpty()) {
            val y = size.height - frac(floor) * size.height
            var x = 0f
            while (x < size.width) { drawRect(Pawn.Muted, topLeft = Offset(x, y), size = Size(6f, 1f)); x += 12f }
        }
    }
}

@Composable
private fun Stats(s: AudioTestState) {
    if (s.durationMs == 0L) return
    val snr = s.speechDb - s.noiseFloorDb
    val band = s.highBandDb?.let {
        if (it < AudioTester.NARROW_DB) "NARROWBAND ~8 kHz (%.0f dB)".format(it) else "wideband 16 kHz (%.0f dB)".format(it)
    } ?: "— (speak to measure)"
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        StatLine("voice (p95)", "%.0f dBFS".format(s.speechDb) + if (s.gainDb > 0f) " (raw %.0f, +%.0f dB gain)".format(s.speechDb - s.gainDb, s.gainDb) else "", s.speechDb < -40f)
        StatLine("noise floor", "%.0f dBFS".format(s.noiseFloorDb), false)
        StatLine("signal/noise", "%.0f dB".format(snr), snr < 15f)
        StatLine("bandwidth", band, (s.highBandDb ?: 0f) < AudioTester.NARROW_DB)
        StatLine("clipped samples", "${s.clipped}", s.clipped > 0)
        StatLine("dropouts", "${s.dropouts}" + if (s.silentStart) " · silent start" else "", s.dropouts > 0 || s.silentStart)
    }
}

@Composable
private fun StatLine(k: String, v: String, bad: Boolean) = Row {
    Text(k, color = Pawn.Muted, fontFamily = PawnMono, fontSize = 11.sp, modifier = Modifier.width(120.dp))
    Text(v, color = if (bad) Pawn.Amber else Pawn.Text, fontFamily = PawnMono, fontSize = 11.sp)
}
