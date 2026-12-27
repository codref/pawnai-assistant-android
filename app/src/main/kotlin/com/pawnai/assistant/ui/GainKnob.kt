package com.pawnai.assistant.ui

import android.media.AudioDeviceInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pawnai.assistant.audio.MicHub
import com.pawnai.assistant.recorder.GainSetting
import com.pawnai.assistant.recorder.InputGain
import kotlin.math.roundToInt

/**
 * The input gain of a take or of ambient, live: AUTO (the gain follows the voice, the slider is its
 * ceiling) or a fixed gain. Shows the gain being applied now and which microphone is in use.
 */
@Composable
fun GainKnob(gain: InputGain, accent: Color, modifier: Modifier = Modifier) {
    val s by gain.setting.collectAsStateWithLifecycle()
    val applied by gain.appliedDb.collectAsStateWithLifecycle()
    Row(modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        HudLabel("gain", size = 10.sp)
        Spacer(Modifier.width(6.dp))
        HudChip("AUTO", if (s.auto) accent else Pawn.Muted, filled = s.auto) { gain.update { it.copy(auto = !it.auto) } }
        Slider(
            value = s.db,
            onValueChange = { v -> gain.update { it.copy(db = v.roundToInt().toFloat()) } },
            valueRange = 0f..GainSetting.MAX_DB,
            colors = SliderDefaults.colors(
                thumbColor = accent, activeTrackColor = accent.copy(alpha = 0.7f), inactiveTrackColor = Pawn.CyanDim.copy(alpha = 0.4f),
            ),
            modifier = Modifier.weight(1f).height(28.dp).padding(horizontal = 6.dp),
        )
        Column2(
            top = if (s.auto) "+${fmt(applied)} dB" else "+${s.db.roundToInt()} dB",
            bottom = if (s.auto) "≤${s.db.roundToInt()} · ${micName()}" else micName(),
            color = accent,
        )
    }
}

@Composable
private fun Column2(top: String, bottom: String, color: Color) {
    Column(horizontalAlignment = Alignment.End) {
        HudLabel(top, color = color, size = 11.sp)
        HudLabel(bottom, size = 9.sp)
    }
}

private fun fmt(db: Float) = if (db % 1f == 0f) db.roundToInt().toString() else "%.1f".format(db)

/** The microphone the capture is routed to right now. */
private fun micName(): String = when (MicHub.routed?.type) {
    null -> "mic"
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone mic"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "bt mic"
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "headset mic"
    else -> "mic"
}
