package com.pawnai.assistant.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.playback.SoundFx
import com.pawnai.assistant.player.Crossfade
import com.pawnai.assistant.player.Equaliser
import com.pawnai.assistant.ui.hud.HudChoice
import com.pawnai.assistant.ui.hud.HudSheet
import com.pawnai.assistant.ui.hud.HudSlider
import com.pawnai.assistant.ui.hud.HudSwitchRow
import com.pawnai.assistant.ui.hud.HudText
import com.pawnai.assistant.ui.hud.HudType
import com.pawnai.assistant.ui.hud.Pawn
import com.pawnai.assistant.ui.hud.Space
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SoundSheet(app: AppContainer, onDismiss: () -> Unit) = HudSheet(onDismiss, "Sound") { SoundControls(app) }

/** Equaliser, level volume and crossfade: in the player's sheet and in the settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundControls(app: AppContainer) {
    val settings = app.playbackSettings
    val c by settings.config.collectAsState()
    if (SoundFx.supported) {
        HudSwitchRow("Equaliser", c.equaliser, { settings.setEqualiser(it); app.playback.soundChanged() })
        var gains by remember(c.gains) { mutableStateOf(Equaliser.fit(c.gains)) }
        fun use(g: List<Float>) { settings.setGains(g); if (!settings.current.equaliser) settings.setEqualiser(true); app.playback.soundChanged() }
        Row(Modifier.fillMaxWidth().alpha(if (c.equaliser) 1f else 0.45f)) {
            Equaliser.BANDS.forEachIndexed { i, hz ->
                Band(hz, gains[i], { v -> gains = gains.toMutableList().also { it[i] = v } }, { use(gains) }, Modifier.weight(1f))
            }
        }
        val preset = Equaliser.presetOf(gains)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Equaliser.PRESETS.forEach { (name, g) -> HudChoice(name, c.equaliser && name == preset) { use(g) } }
        }
        HudSwitchRow("Level volume", c.levelVolume, { settings.setLevelVolume(it); app.playback.soundChanged() }, detail = "Quiet and loud recordings end up closer: good for podcasts on the go.")
    }
    var fade by remember(c.crossfadeS) { mutableFloatStateOf(c.crossfadeS.toFloat()) }
    HudText("Crossfade · " + if (fade < 1) "off" else "${fade.roundToInt()} s")
    HudSlider(fade, { fade = it }, valueRange = 0f..Crossfade.MAX_S.toFloat(), steps = Crossfade.MAX_S - 1, label = "Crossfade", onDone = { settings.setCrossfade(fade.roundToInt()) })
    HudText("One song melts into the next. Music only; tracks of the same album played in order stay joined as they were made.", color = Pawn.Muted, style = HudType.small)
}

/** One band: a column of cells that lights up from the middle. */
@Composable
private fun Band(hz: Int, gain: Float, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val name = if (hz >= 1000) "${if (hz % 1000 == 0) "${hz / 1000}" else "%.1f".format(java.util.Locale.ROOT, hz / 1000f)}k" else "$hz"
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        HudText("${if (gain > 0) "+" else ""}${gain.roundToInt()}", color = if (gain == 0f) Pawn.Muted else Pawn.Cyan, style = HudType.micro, textAlign = TextAlign.Center)
        Canvas(
            Modifier.fillMaxWidth().height(140.dp).semantics {
                contentDescription = "$name hertz"
                progressBarRangeInfo = ProgressBarRangeInfo(gain, -Equaliser.MAX_DB..Equaliser.MAX_DB)
                setProgress { change(it.coerceIn(-Equaliser.MAX_DB, Equaliser.MAX_DB)); done(); true }
            }.pointerInput(Unit) {
                fun at(y: Float) = ((0.5f - y / size.height) * 2 * Equaliser.MAX_DB).roundToInt().toFloat().coerceIn(-Equaliser.MAX_DB, Equaliser.MAX_DB)
                awaitEachGesture {
                    val down = awaitFirstDown().also { it.consume() }
                    change(at(down.position.y))
                    verticalDrag(down.id) { it.consume(); change(at(it.position.y)) }
                    done()
                }
            },
        ) {
            val cells = 2 * CELLS + 1
            val h = size.height / cells
            val w = size.width * 0.56f
            val x = (size.width - w) / 2
            val level = (gain / Equaliser.MAX_DB * CELLS).roundToInt()
            for (i in 0 until cells) {
                val n = CELLS - i
                val lit = n == 0 || n > 0 && n <= level || n < 0 && n >= level
                val hot = abs(n) / CELLS.toFloat()
                val color = if (!lit) Pawn.Line.copy(alpha = 0.6f) else if (n == level && level != 0) Pawn.Hot else Pawn.Cyan.copy(alpha = 0.55f + 0.45f * hot)
                drawRect(color, Offset(x, i * h + h * 0.18f), Size(w, h * 0.64f))
            }
        }
        HudText(name, color = Pawn.Muted, style = HudType.micro, textAlign = TextAlign.Center)
    }
}

private const val CELLS = 8
