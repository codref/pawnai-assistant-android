package com.pawnai.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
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

    private val _dump = MutableStateFlow(prefs.getBoolean("dump", false))
    /** Keep the last minute of each session's microphone audio on the phone (Settings → Diagnostics). */
    val dump: StateFlow<Boolean> = _dump.asStateFlow()
    fun setDump(on: Boolean) { _dump.value = on; prefs.edit().putBoolean("dump", on).apply() }

    /** Input gain for a capture on [plan]. */
    fun gainFor(plan: RoutePlan): Float = if (plan.headsetMic) _headsetMicGainDb.value else 0f

    companion object { const val MAX_GAIN_DB = 30f }
}

/** A connected headset, as far as the session cares. */
data class Headset(val kind: Kind, val name: String, val hasMic: Boolean) {
    enum class Kind(val label: String) { WIRED("wired"), USB("USB"), BLUETOOTH("Bluetooth"), LE_AUDIO("LE Audio") }
    val label: String get() = "$name (${kind.label}${if (hasMic) "" else ", no mic"})"
    /** Stable across reconnects: what the user's route choice is saved as. */
    val id: String get() = "${kind.name}:$name"
}

/**
 * Where Pawn talks and listens, as the user picks it: [AUTO] (the first headset, else the phone),
 * [PHONE] (loudspeaker and phone mic even with a headset connected), or one headset by [Headset.id].
 */
data class RouteChoice(val id: String, val label: String, val headset: Headset?) {
    val short: String get() = when (id) {
        AUTO -> "AUTO"
        PHONE -> "PHONE"
        else -> headset?.name?.split(' ')?.firstOrNull()?.uppercase()?.take(10) ?: "?"
    }
    companion object {
        const val AUTO = "auto"
        const val PHONE = "phone"
    }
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
    /**
     * Our voice reaches the mic and nothing cancels it: Bluetooth playback (A2DP, outside the call
     * path, so no echo-canceller reference) heard by the phone's mic. The device may be a speakerphone
     * or a car, not headphones, and the app cannot tell which. Voice barge-in would hear Pawn itself,
     * so only a tap interrupts, and listening waits for the playback tail to die out.
     */
    val hearsItself: Boolean = false,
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
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    /** Every connected headset, in the order the system lists them. */
    private val _connected = MutableStateFlow<List<Headset>>(emptyList())
    val connected: StateFlow<List<Headset>> = _connected.asStateFlow()

    private val _choice = MutableStateFlow(prefs.getString(KEY_ROUTE, RouteChoice.AUTO) ?: RouteChoice.AUTO)
    /** The user's pick ([RouteChoice.AUTO], [RouteChoice.PHONE] or a [Headset.id]); it is kept while that headset is away. */
    val choice: StateFlow<String> = _choice.asStateFlow()

    /** The headset sessions use: the chosen one, the first one on Auto (or when the chosen one is away), none on Phone. */
    private val _headset = MutableStateFlow<Headset?>(null)
    val headset: StateFlow<Headset?> = _headset.asStateFlow()

    /** What the picker offers: Auto, the phone, then each connected headset (plus the chosen one while it is away). */
    fun choices(): List<RouteChoice> = buildList {
        add(RouteChoice(RouteChoice.AUTO, "Auto · first headset, else the phone", null))
        add(RouteChoice(RouteChoice.PHONE, "Phone · loudspeaker and phone mic", null))
        _connected.value.forEach { add(RouteChoice(it.id, it.label, it)) }
        val c = _choice.value
        if (c != RouteChoice.AUTO && c != RouteChoice.PHONE && none { it.id == c }) {
            add(RouteChoice(c, c.substringAfter(':') + " (not connected)", null))
        }
    }

    /** True when the chosen headset is not connected, so Auto is used instead. */
    val choiceMissing: Boolean get() {
        val c = _choice.value
        return c != RouteChoice.AUTO && c != RouteChoice.PHONE && _connected.value.none { it.id == c }
    }

    /** Pick a route; a running session takes it at its next start or resume. */
    fun choose(id: String) {
        _choice.value = id
        prefs.edit().putString(KEY_ROUTE, id).apply()
        refresh()
    }

    /** The next route after the current pick: Auto → Phone → each connected headset → Auto. */
    fun cycle() {
        val ids = listOf(RouteChoice.AUTO, RouteChoice.PHONE) + _connected.value.map { it.id }
        val i = ids.indexOf(_choice.value)
        choose(ids[(i + 1).mod(ids.size)])
    }

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }

    init {
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        refresh()
    }

    private fun name(d: AudioDeviceInfo) = d.productName?.toString()?.takeIf { it.isNotBlank() && it != Build.MODEL } ?: "Headset"

    private fun kindOf(type: Int): Headset.Kind? = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> Headset.Kind.WIRED
        AudioDeviceInfo.TYPE_USB_HEADSET -> Headset.Kind.USB
        AudioDeviceInfo.TYPE_BLE_HEADSET -> Headset.Kind.LE_AUDIO
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> Headset.Kind.BLUETOOTH
        else -> null
    }

    private fun refresh() {
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val comm = am.availableCommunicationDevices
        // One entry per physical headset: a Bluetooth headset shows up as both A2DP and SCO outputs.
        val found = outs.mapNotNull { d -> kindOf(d.type)?.let { k -> d to k } }
            .groupBy { (d, k) -> k to name(d) }
            .map { (key, devs) ->
                val (kind, n) = key
                val types = devs.map { it.first.type }.toSet()
                val hasMic = when (kind) {
                    Headset.Kind.WIRED -> AudioDeviceInfo.TYPE_WIRED_HEADSET in types
                    Headset.Kind.USB -> ins.any { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                    Headset.Kind.LE_AUDIO -> true
                    Headset.Kind.BLUETOOTH -> comm.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && name(it) == n }
                }
                Headset(kind, n, hasMic)
            }
        if (found != _connected.value) Log.i(TAG, "headsets: ${found.joinToString { it.label }.ifEmpty { "none" }}")
        _connected.value = found
        val c = _choice.value
        val h = when (c) {
            RouteChoice.PHONE -> null
            RouteChoice.AUTO -> found.firstOrNull()
            else -> found.firstOrNull { it.id == c } ?: found.firstOrNull()
        }
        if (h != _headset.value) Log.i(TAG, "headset in use: ${h?.label ?: "none"} (choice $c)")
        _headset.value = h
    }

    /** A connected device of [h] whose type is one of [types], or null. */
    private fun deviceOf(h: Headset?, types: List<Int>, devices: Array<AudioDeviceInfo>): AudioDeviceInfo? =
        types.firstNotNullOfOrNull { t -> devices.firstOrNull { it.type == t && (h == null || name(it) == h.name) } }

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
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), CALL, MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                // With a headset plugged in but "Phone" chosen, the capture must not follow the headset.
                if (_connected.value.isNotEmpty()) listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC) else emptyList(), false,
            )
            h.kind == Headset.Kind.WIRED || h.kind == Headset.Kind.USB -> RoutePlan(
                "${h.label} · full-band" + if (h.hasMic) ", headset mic" else ", phone mic",
                h, AudioManager.MODE_NORMAL, emptyList(), ASSISTANT, MediaRecorder.AudioSource.VOICE_RECOGNITION,
                if (h.hasMic) listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET) else listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC),
                true,
            )
            btPhoneMic || !h.hasMic -> RoutePlan(
                "${h.label} · full-quality playback, phone mic", h, AudioManager.MODE_NORMAL, emptyList(), ASSISTANT,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, listOf(AudioDeviceInfo.TYPE_BUILTIN_MIC),
                echoFree = false, hearsItself = true,
            )
            else -> RoutePlan(
                "${h.label} · headset mic (call audio)", h, AudioManager.MODE_IN_COMMUNICATION,
                listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO), CALL,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, emptyList(), true,
            )
        }
    }

    /** The input device a plan wants, if it is connected: the chosen headset's own, by name, when there are several. */
    fun mic(plan: RoutePlan): AudioDeviceInfo? {
        val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val own = plan.headset.takeIf { plan.headsetMic }
        return deviceOf(own, plan.micTypes, ins) ?: deviceOf(null, plan.micTypes, ins)
    }

    /** The output a plan plays to when it is not on the call path: the chosen headset by name, or null (system default). */
    fun output(plan: RoutePlan): AudioDeviceInfo? {
        val h = plan.headset ?: return null
        if (plan.audioMode == AudioManager.MODE_IN_COMMUNICATION) return null
        val types = when (h.kind) {
            Headset.Kind.WIRED -> listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            Headset.Kind.USB -> listOf(AudioDeviceInfo.TYPE_USB_HEADSET)
            Headset.Kind.LE_AUDIO -> listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)
            Headset.Kind.BLUETOOTH -> listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        }
        return deviceOf(h, types, am.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
    }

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
            val comm = am.availableCommunicationDevices.toTypedArray()
            // Several Bluetooth headsets: the chosen one, by name.
            val dev = deviceOf(plan.headset, plan.commDeviceTypes, comm) ?: deviceOf(null, plan.commDeviceTypes, comm)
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
        private const val KEY_ROUTE = "route"
        val CALL: AudioAttributes = SpeakerRoute.attributes
        val ASSISTANT: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
