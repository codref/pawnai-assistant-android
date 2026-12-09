package com.pawnai.assistant.bridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.CancellationSignal
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.PhoneEvent
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Periodic samples taken on each upload pass (≈ every 15 min): coarse location and device status. */
internal object Samplers {
    private const val MIN_INTERVAL_MS = 10 * 60_000L

    suspend fun sample(context: Context, bridge: PhoneBridge) {
        val s = bridge.settings
        val now = System.currentTimeMillis()
        if (s.current.isOn(EventKind.LOCATION) && now - s.lastSample("location") >= MIN_INTERVAL_MS) {
            LocationSampler.sample(context)?.let { bridge.record(it); s.setLastSample("location", now) }
        }
        if (s.current.isOn(EventKind.STATUS) && now - s.lastSample("status") >= MIN_INTERVAL_MS) {
            bridge.record(DeviceStatusSampler.sample(context, now)); s.setLastSample("status", now)
        }
        if (s.current.isOn(EventKind.TRACE)) {
            val sensors = (context.applicationContext as com.pawnai.assistant.PawnApp).sensors
            runCatching { com.pawnai.assistant.sensors.SensorBridge.queueTraces(bridge, sensors.store, now) }
                .onFailure { android.util.Log.w("Samplers", "traces: ${it.message}") }
        }
        if (s.current.isOn(EventKind.PLACE)) {
            val sensors = (context.applicationContext as com.pawnai.assistant.PawnApp).sensors
            runCatching { com.pawnai.assistant.sensors.SensorBridge.queueMarks(bridge, sensors.store) }
                .onFailure { android.util.Log.w("Samplers", "marks: ${it.message}") }
        }
    }
}

/**
 * Coarse location only (ACCESS_COARSE_LOCATION, ~2 km fuzz by the OS), rounded to 3 decimals.
 * Prefers a fresh network fix; falls back to the last known one if it is under 30 minutes old.
 */
internal object LocationSampler {
    suspend fun sample(context: Context): PhoneEvent? {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        val loc = try {
            withTimeoutOrNull(15_000) { current(lm, provider, context) }
                ?: lm.getLastKnownLocation(provider)?.takeIf { System.currentTimeMillis() - it.time < 30 * 60_000L }
        } catch (_: SecurityException) { null } ?: return null
        val lat = round3(loc.latitude); val lon = round3(loc.longitude)
        return PhoneEvent(
            EventKind.LOCATION, loc.time, "location:${loc.time / 60_000}",
            buildJsonObject {
                put("lat", lat); put("lon", lon)
                if (loc.hasAccuracy()) put("accuracy_m", loc.accuracy.roundToInt())
                put("provider", provider)
            },
        )
    }

    private suspend fun current(lm: LocationManager, provider: String, context: Context): Location? =
        suspendCancellableCoroutine { cont ->
            val cancel = CancellationSignal()
            cont.invokeOnCancellation { cancel.cancel() }
            try {
                lm.getCurrentLocation(provider, cancel, context.mainExecutor) { cont.resume(it) }
            } catch (e: SecurityException) {
                cont.resume(null)
            }
        }

    private fun round3(v: Double) = (v * 1000).roundToInt() / 1000.0
}

/** Battery level and charging, network type, ringer mode. No permission needed. */
internal object DeviceStatusSampler {
    fun sample(context: Context, now: Long): PhoneEvent {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (l >= 0 && scale > 0) (l * 100 / scale) else null
        }
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val network = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        val ringer = when (context.getSystemService(AudioManager::class.java)?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            else -> "unknown"
        }
        return PhoneEvent(
            EventKind.STATUS, now, "status:${now / 60_000}",
            buildJsonObject {
                level?.let { put("battery_pct", it) }
                put("charging", plugged); put("network", network); put("ringer", ringer)
            },
            text = "Phone status: battery ${level ?: "?"}%${if (plugged) " charging" else ""}, $network, ringer $ringer",
        )
    }
}
