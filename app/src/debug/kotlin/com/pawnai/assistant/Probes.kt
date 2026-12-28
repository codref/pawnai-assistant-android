package com.pawnai.assistant

import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pawnai.assistant.spike.BargeInProbe
import com.pawnai.assistant.spike.EchoProbe
import com.pawnai.assistant.spike.LlmProbe
import com.pawnai.assistant.spike.SpikeLog
import com.pawnai.assistant.spike.SpikeScreen
import com.pawnai.assistant.spike.SttProbe
import com.pawnai.assistant.spike.SuspendingTts
import com.pawnai.assistant.spike.VadFileProbe
import com.pawnai.assistant.spike.WakeBatteryService
import com.pawnai.assistant.spike.WakeFileProbe
import com.pawnai.assistant.widget.PlayerWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Development probes (docs/SPIKE-RESULTS.md): debug builds only. */
object Probes {
    private var running by mutableStateOf(false)

    @Composable
    fun Screen(header: @Composable () -> Unit) {
        val context = LocalContext.current
        SpikeScreen(running, { run(context, it, null) }) { header(); WidgetPreviews(context.pawn) }
    }

    fun run(context: Context, which: String, intent: Intent?) {
        if (which == "battery" || which == "battery-stop") {
            val i = Intent(context, WakeBatteryService::class.java)
            if (which == "battery-stop") i.action = WakeBatteryService.ACTION_STOP
            i.putExtra("minutes", intent?.getIntExtra("minutes", 60) ?: 60)
            i.putExtra("phase", intent?.getIntExtra("phase", 4) ?: 4)
            context.startForegroundService(i)
            return
        }
        if (running) return
        running = true
        context.pawn.scope.launch(Dispatchers.Main) {
            val tts = runCatching { SuspendingTts.create(context) }.getOrElse {
                SpikeLog.i("TTS init failed: ${it.message}"); running = false; return@launch
            }
            suspend fun probe(name: String, vararg on: String, block: suspend () -> Unit) {
                if (which in on) runCatching { block() }.onFailure { SpikeLog.i("$name probe crashed: $it") }
            }
            try {
                probe("STT", "stt", "all") { SttProbe(context).run(tts) }
                probe("VAD file", "vadfile") { VadFileProbe(context).run() }
                probe("LLM", "llm") { LlmProbe(context, intent?.getStringExtra("model"), intent?.getStringExtra("backend")).run() }
                probe("Wake file", "wakefile") { WakeFileProbe(context).run() }
                probe("Barge-in", "bargein") { BargeInProbe(context).run(tts) }
                probe("Echo", "echo", "all") { EchoProbe(context).run(tts) }
                SpikeLog.i("== done ==")
            } finally {
                tts.shutdown()
                running = false
            }
        }
    }
}

/** The home-screen widget in its three sizes, without touching the home screen. */
@Composable
private fun WidgetPreviews(app: AppContainer) {
    val views by produceState(emptyList<Triple<Int, Int, RemoteViews>>()) { value = PlayerWidget.previews(app) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((w, h, v) in views) AndroidView({ v.apply(it, FrameLayout(it)) }, Modifier.size(w.dp, h.dp))
    }
}
