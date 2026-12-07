package com.pawnai.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The user's choice of session style. AUTO = conversation when a headset is connected. */
enum class ModePref(val label: String) { AUTO("Auto"), SPEAKER("Speaker"), CONVERSATION("Conversation") }

/** Session preferences that are not about the voice. */
class SessionPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(ModePref.entries.find { it.name == prefs.getString("mode", null) } ?: ModePref.AUTO)
    val mode: StateFlow<ModePref> = _mode.asStateFlow()
    private val _btPhoneMic = MutableStateFlow(prefs.getBoolean("btPhoneMic", false))
    /** With Bluetooth headphones: listen with the phone's mic and keep full-quality (A2DP) playback. */
    val btPhoneMic: StateFlow<Boolean> = _btPhoneMic.asStateFlow()

    fun setMode(m: ModePref) { _mode.value = m; prefs.edit().putString("mode", m.name).apply() }
    fun setBtPhoneMic(on: Boolean) { _btPhoneMic.value = on; prefs.edit().putBoolean("btPhoneMic", on).apply() }

    private val _headsetMicGainDb = MutableStateFlow(prefs.getFloat("headsetMicGainDb", 0f))
    /** Digital boost for a headset's own mic (Bluetooth call mics are often very quiet). Phone mic: never boosted. */
    val headsetMicGainDb: StateFlow<Float> = _headsetMicGainDb.asStateFlow()
    fun setHeadsetMicGainDb(db: Float) {
        val v = db.coerceIn(0f, MAX_GAIN_DB)
        _headsetMicGainDb.value = v; prefs.edit().putFloat("headsetMicGainDb", v).apply()
    }

    /** Input gain for a capture on [plan]. */
    fun gainFor(plan: RoutePlan): Float = if (plan.headsetMic) _headsetMicGainDb.value else 0f

    companion object { const val MAX_GAIN_DB = 30f }
}

/** A connected headset, as far as the session cares. */
data class Headset(val kind: Kind, val name: String, val hasMic: Boolean) {
    enum class Kind(val label: String) { WIRED("wired"), USB("USB"), BLUETOOTH("Bluetooth"), LE_AUDIO("LE Audio") }
    val label: String get() = "$name (${kind.label}${if (hasMic) "" else ", no mic"})"
}

/** Everything a session needs to know to play and capture on one route. */
data class RoutePlan(
    val label: String,
    val headset: Headset?,
    /** MODE_IN_COMMUNICATION (echo-cancelled call path) or MODE_NORMAL. */
    val audioMode: Int,
    /** For MODE_IN_COMMUNICATION: the device type to route the call path to. */
    val commDeviceTypes: List<Int>,
    val playback: AudioAttributes,
    val captureSource: Int,
    /** Input device to pin the capture to; null = platform default for the source. */
    val micTypes: List<Int>,
    /** Our own voice cannot reach the mic (headphones), so barge-in can be more eager. */
    val echoFree: Boolean,
) {
    /** The capture comes from the headset's own mic (not the phone's). */
    val headsetMic: Boolean get() = headset != null && headset.hasMic && AudioDeviceInfo.TYPE_BUILTIN_MIC !in micTypes
}

/**
 * Watches audio devices and enters/leaves the route a session should use:
 * - no headset: loudspeaker on the call path (echo canceller, barge-in), as measured in phase 1;
 * - wired / USB headset: normal mode, full-band playback, the headset's mic (or the phone's for
 *   plain headphones);
 * - Bluetooth: the headset's mic over SCO / LE Audio on the call path (narrower audio, true duplex),
 *   or, with [SessionPrefs.btPhoneMic], full-quality A2DP playback and the phone's mic.
 */
class AudioRoutes(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val _headset = MutableStateFlow<Headset?>(null)
    val headset: StateFlow<Headset?> = _headset.asStateFlow()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }

    init {
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        refresh()
    }

    private fun refresh() {
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        fun name(d: AudioDeviceInfo) = d.productName?.toString()?.takeIf { it.isNotBlank() && it != android.os.Build.MODEL } ?: "Headset"
        val h = outs.firstNotNullOfOrNull { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> Headset(Headset.Kind.WIRED, name(d), true)
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> Headset(Headset.Kind.WIRED, name(d), false)
                AudioDeviceInfo.TYPE_USB_HEADSET -> Headset(Headset.Kind.USB, name(d), ins.any { it.type == AudioDeviceInfo.TYPE_USB_HEADSET })
                AudioDeviceInfo.TYPE_BLE_HEADSET -> Headset(Headset.Kind.LE_AUDIO, name(d), true)
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO ->
                    Headset(Headset.Kind.BLUETOOTH, name(d), am.availableCommunicationDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO })
                else -> null
            }
        }
        if (h != _headset.value) Log.i(TAG, "headset: ${h?.label ?: "none"}")
        _headset.value = h
    }

    /** Conversation style for this preference and the current devices. */
    fun conversational(pref: ModePref): Boolean = when (pref) {
        ModePref.AUTO -> _headset.value != null
        ModePref.SPEAKER -> false
        ModePref.CONVERSATION -> true
    }

    fun plan(btPhoneMic: Boolean): RoutePlan {
        val h = _headset.value
        return when {
            h == null -> RoutePlan(
                "loudspeaker · call path (echo-cancelled)", null, AudioManager.MODE_IN_COMMUNICATION,
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), CALL, MediaRecorder.AudioSource.VOICE_COMMUNICATION, emptyList(), false,
            )
            h.kind == Headset.Kind.WIRED || h.kind == Headset.Kind.USB -> RoutePlan(
                "${h.label} · full-band" + if (h.hasMic) ", headset mic" else ", phone mic",
                h, AudioManager.MODE_NORMAL, emptyList(), ASSISTANT, MediaRecorder.AudioSource.VOICE_RECOGNITION,
                if (h.hasMic) listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET) else listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC),
                true,
            )
            btPhoneMic || !h.hasMic -> RoutePlan(
                "${h.label} · full-quality playback, phone mic", h, AudioManager.MODE_NORMAL, emptyList(), ASSISTANT,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC), true,
            )
            else -> RoutePlan(
                "${h.label} · headset mic (call audio)", h, AudioManager.MODE_IN_COMMUNICATION,
                listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO), CALL,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, emptyList(), true,
            )
        }
    }

    /** The input device a plan wants, if it is connected. */
    fun mic(plan: RoutePlan): AudioDeviceInfo? =
        plan.micTypes.firstNotNullOfOrNull { t -> am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == t } }

    private var previousMode = AudioManager.MODE_NORMAL
    private var focus: AudioFocusRequest? = null

    /**
     * Take the route. [onFocus] reports what another app (usually a phone call) does to our audio focus:
     * [FocusChange.LOST] for good, [FocusChange.PAUSED] for a while, [FocusChange.BACK] when it returns.
     */
    fun enter(plan: RoutePlan, onFocus: (FocusChange) -> Unit) {
        previousMode = am.mode
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(plan.playback)
            .setOnAudioFocusChangeListener({ change ->
                Log.i(TAG, "audio focus change $change")
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> onFocus(FocusChange.LOST)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onFocus(FocusChange.PAUSED)
                    AudioManager.AUDIOFOCUS_GAIN -> onFocus(FocusChange.BACK)
                }
            }, Handler(Looper.getMainLooper()))
            .build()
            .also { am.requestAudioFocus(it) }
        apply(plan)
    }

    /** Set the audio mode and communication device for [plan] (again after a call, which takes them over). */
    fun apply(plan: RoutePlan) {
        am.mode = plan.audioMode
        if (plan.audioMode == AudioManager.MODE_IN_COMMUNICATION) {
            val dev = plan.commDeviceTypes.firstNotNullOfOrNull { t -> am.availableCommunicationDevices.firstOrNull { it.type == t } }
            val ok = dev?.let { am.setCommunicationDevice(it) } ?: false
            Log.i(TAG, "route: ${plan.label} → communication device ${dev?.type} ok=$ok")
        } else {
            Log.i(TAG, "route: ${plan.label}")
        }
    }

    fun exit() {
        am.clearCommunicationDevice()
        am.mode = previousMode
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
    }

    enum class FocusChange { LOST, PAUSED, BACK }

    companion object {
        private const val TAG = "PawnRoute"
        val CALL: AudioAttributes = SpeakerRoute.attributes
        val ASSISTANT: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
