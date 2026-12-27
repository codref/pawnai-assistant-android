package com.pawnai.assistant.sensors

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.BatteryManager
import android.util.Log
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the logger is doing, for the Console card, the notification and the settings page. */
data class LoggerStatus(
    val running: Boolean = false,
    val motion: Motion = Motion.UNKNOWN,
    val gps: Boolean = false,
    val lastFix: Sample? = null,
    val samples: Int = 0,
    val steps: Long? = null,
    val pressureHpa: Float? = null,
    val tempC: Float? = null,
    /** No location provider is enabled (the phone's location switch is off). */
    val locationOff: Boolean = false,
)

/**
 * The sampling loop behind [SensorService]: the accelerometer (batched, 5 Hz) drives a
 * [MotionClassifier]; each motion state picks a [SamplingPolicy] plan for location updates; every fix
 * becomes a [Sample] with the latest steps / pressure / temperature. While STILL the GPS is off and the
 * significant-motion trigger (a wake-up sensor) brings it back as soon as the phone moves.
 */
class SensorLogger(private val context: Context, private val store: SensorStore, private val scope: CoroutineScope) {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val lm = context.getSystemService(LocationManager::class.java)
    private val classifier = MotionClassifier()

    private val _status = MutableStateFlow(LoggerStatus())
    val status: StateFlow<LoggerStatus> = _status.asStateFlow()

    @Volatile private var steps: Long? = null
    @Volatile private var pressure: Float? = null
    @Volatile private var temp: Float? = null
    @Volatile private var lastSpeed: Pair<Long, Float>? = null
    @Volatile private var lastWrite = 0L
    /** Time of the newest fix written: re-requesting updates makes the provider re-deliver its cached fix. */
    @Volatile private var lastFixTime = 0L
    private var plan: SamplingPolicy.Plan? = null
    /** Every row as it is written (IO thread). The host runs the parking detector on it. */
    @Volatile var onSample: ((Sample) -> Unit)? = null
    private var heartbeat: Job? = null

    // -- accelerometer windows (event time, so batched deliveries still make 10 s windows)
    private val window = ArrayList<FloatArray>(64)
    private var windowStartNs = 0L

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> accel(e)
                Sensor.TYPE_STEP_COUNTER -> steps = e.values[0].toLong()
                Sensor.TYPE_PRESSURE -> pressure = e.values[0]
                Sensor.TYPE_AMBIENT_TEMPERATURE -> temp = e.values[0]
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val significantMotion = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            // One-shot: the phone moved while we thought it still. Look again with the GPS on.
            Log.i(TAG, "significant motion")
            classifier.reset()
            onMotion(Motion.UNKNOWN)
        }
    }

    private val locationListener = LocationListener { loc -> onFix(loc) }

    /** Location switched on / off in the system: request updates again for the current plan. */
    private val providers = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            Log.i(TAG, "location providers changed")
            plan = null
            arm(classifier.state)
        }
    }

    fun start() {
        if (_status.value.running) return
        _status.value = LoggerStatus(running = true, samples = store.count(startOfDay()))
        lastFixTime = runCatching { store.lastFix()?.ts }.getOrNull() ?: 0L
        listen(Sensor.TYPE_ACCELEROMETER, SensorManager.SENSOR_DELAY_NORMAL, 20_000_000)
        listen(Sensor.TYPE_STEP_COUNTER, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
        listen(Sensor.TYPE_PRESSURE, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
        listen(Sensor.TYPE_AMBIENT_TEMPERATURE, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
        classifier.reset()
        context.registerReceiver(providers, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION), Context.RECEIVER_NOT_EXPORTED)
        arm(Motion.UNKNOWN)
        heartbeat = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(SamplingPolicy.HEARTBEAT_MS)
                if (System.currentTimeMillis() - lastWrite >= SamplingPolicy.HEARTBEAT_MS) write(null)
            }
        }
        Log.i(TAG, "logger on")
    }

    fun stop() {
        if (!_status.value.running) return
        sm?.unregisterListener(sensorListener)
        sm?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sm.cancelTriggerSensor(significantMotion, it) }
        lm?.removeUpdates(locationListener)
        runCatching { context.unregisterReceiver(providers) }
        heartbeat?.cancel(); heartbeat = null
        plan = null
        _status.update { it.copy(running = false, gps = false) }
        Log.i(TAG, "logger off")
    }

    private fun listen(type: Int, rate: Int, latencyUs: Int) {
        val s = sm?.getDefaultSensor(type) ?: return
        sm.registerListener(sensorListener, s, rate, latencyUs)
    }

    private fun accel(e: SensorEvent) {
        if (window.isEmpty()) windowStartNs = e.timestamp
        window += e.values.copyOf(3)
        if (e.timestamp - windowStartNs < WINDOW_NS) return
        val std = MotionClassifier.magnitudeStd(window)
        window.clear()
        val speed = lastSpeed?.takeIf { System.currentTimeMillis() - it.first < 60_000 }?.second?.toDouble()
        val before = classifier.state
        val after = classifier.window(std, speed)
        if (after != before) onMotion(after)
    }

    private fun onMotion(m: Motion) {
        _status.update { it.copy(motion = m) }
        arm(m)
    }

    /** (Re)request location updates for [motion]'s plan; STILL also arms the significant-motion trigger. */
    private fun arm(motion: Motion) {
        val p = SamplingPolicy.plan(motion)
        if (p == plan) return
        plan = p
        lm?.let { lm ->
            try {
                lm.removeUpdates(locationListener)
                val provider = provider(p.gps)
                if (provider == null) {
                    Log.w(TAG, "no location provider (location off?)")
                    _status.update { it.copy(gps = false, locationOff = true) }
                } else {
                    val request = LocationRequest.Builder(p.intervalMs)
                        .setMinUpdateDistanceMeters(p.minDistanceM)
                        .setQuality(if (p.gps) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_LOW_POWER)
                        .build()
                    lm.requestLocationUpdates(provider, request, context.mainExecutor, locationListener)
                    _status.update { it.copy(gps = p.gps, locationOff = false) }
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "location: ${e.message}")
            }
        }
        val trigger = sm?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        if (motion == Motion.STILL) sm.requestTriggerSensor(significantMotion, trigger) else sm.cancelTriggerSensor(significantMotion, trigger)
    }

    private fun provider(gps: Boolean): String? {
        val order = if (gps) listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        else listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        return order.firstOrNull { p -> runCatching { lm?.isProviderEnabled(p) == true }.getOrDefault(false) }
    }

    private fun onFix(loc: Location) {
        if (loc.time <= lastFixTime) return
        lastFixTime = loc.time
        if (loc.hasSpeed()) lastSpeed = System.currentTimeMillis() to loc.speed
        // Collect the accelerometer batch now, so the motion state is current for this fix.
        sm?.flush(sensorListener)
        scope.launch(Dispatchers.IO) { write(loc) }
    }

    private fun write(loc: Location?) {
        val s = Sample(
            ts = loc?.time ?: System.currentTimeMillis(),
            lat = loc?.latitude, lon = loc?.longitude,
            accuracyM = loc?.takeIf { it.hasAccuracy() }?.accuracy,
            speedMps = loc?.takeIf { it.hasSpeed() }?.speed,
            altitudeM = loc?.takeIf { it.hasAltitude() }?.altitude,
            motion = classifier.state, steps = steps, pressureHpa = pressure, tempC = temp, batteryTempC = batteryTemp(),
        )
        runCatching { store.add(s) }.onFailure { Log.w(TAG, "store: ${it.message}") }
        runCatching { onSample?.invoke(s) }.onFailure { Log.w(TAG, "listener: ${it.message}") }
        lastWrite = System.currentTimeMillis()
        _status.update { st ->
            st.copy(lastFix = if (s.hasFix) s else st.lastFix, samples = st.samples + 1, steps = steps, pressureHpa = pressure, tempC = temp)
        }
    }

    private fun batteryTemp(): Float? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }

    companion object {
        private const val TAG = "SensorLogger"
        private const val WINDOW_NS = 10_000_000_000L

        fun startOfDay(now: Long = System.currentTimeMillis()): Long =
            LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli().coerceAtMost(now)
    }
}
