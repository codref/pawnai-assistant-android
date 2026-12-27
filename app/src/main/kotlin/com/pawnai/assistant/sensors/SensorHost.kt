package com.pawnai.assistant.sensors

import android.Manifest
import android.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.CancellationSignal
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.bridge.BridgeWork
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.PlaceKind
import com.pawnai.assistant.sdk.PlaceMark
import com.pawnai.assistant.sdk.PlaceRelative
import com.pawnai.assistant.sdk.PlaceStat
import com.pawnai.assistant.sdk.SensorControl
import com.pawnai.assistant.sdk.SensorException
import com.pawnai.assistant.sdk.SensorSummary
import com.pawnai.assistant.sdk.StatsRange
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Sensor recording settings (SharedPreferences "sensors"). */
data class SensorPrefs(val enabled: Boolean = false, val retentionDays: Int = 90, val autoParking: Boolean = false)

/**
 * Sensor recording on the phone: the switch, the [SensorLogger] (run inside [SensorService], a
 * location foreground service), and marks (parking, named places) for the places skill.
 */
class SensorHost(private val app: AppContainer) : SensorControl {
    private val prefs = app.getSharedPreferences("sensors", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(
        SensorPrefs(prefs.getBoolean(KEY_ENABLED, false), prefs.getInt(KEY_RETENTION, 90), prefs.getBoolean(KEY_AUTO_PARKING, false)),
    )
    val settings: StateFlow<SensorPrefs> = _settings.asStateFlow()
    override val enabled: Boolean get() = _settings.value.enabled

    val store by lazy { SensorStore(app) }
    val logger by lazy { SensorLogger(app, store, app.scope).also { it.onSample = ::onLogged } }
    private val parking = ParkingDetector()
    val status get() = logger.status

    private val _error = MutableStateFlow<String?>(null)
    /** Why logging is not running although it is on (permission, service refused). */
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Bumped on every mark change, so screens re-read the list. */
    private val _marksVersion = MutableStateFlow(0)
    val marksVersion: StateFlow<Int> = _marksVersion.asStateFlow()

    override suspend fun setEnabled(on: Boolean) {
        if (on && !SensorPermissions.hasLocation(app)) {
            _error.value = "Location permission is not granted."
            throw SensorException(SensorException.Reason.NO_PERMISSION)
        }
        update { it.copy(enabled = on) }
        if (on) {
            if (!start()) throw SensorException(SensorException.Reason.NOT_STARTED, "the location service could not start")
        } else stop()
    }

    fun setRetentionDays(days: Int) = update { it.copy(retentionDays = days.coerceIn(1, 3650)) }

    fun setAutoParking(on: Boolean) {
        update { it.copy(autoParking = on) }
        synchronized(parking) { parking.reset() }
    }

    private fun update(f: (SensorPrefs) -> SensorPrefs) {
        val v = f(_settings.value)
        prefs.edit().putBoolean(KEY_ENABLED, v.enabled).putInt(KEY_RETENTION, v.retentionDays).putBoolean(KEY_AUTO_PARKING, v.autoParking).apply()
        _settings.value = v
    }

    /** From the foreground (MainActivity): a location FGS can only start while the app is visible. */
    fun resumeIfEnabled() {
        if (enabled && !status.value.running && SensorPermissions.hasLocation(app)) start()
    }

    private fun start(): Boolean = try {
        app.startForegroundService(Intent(app, SensorService::class.java))
        _error.value = null
        true
    } catch (e: Exception) {
        Log.w(TAG, "sensor service: ${e.message}")
        _error.value = "The location service could not start (open the app and try again)."
        false
    }

    private fun stop() {
        logger.stop()
        app.startService(Intent(app, SensorService::class.java).setAction(SensorService.ACTION_DONE))
    }

    /** Called by [SensorService] once it is in the foreground. */
    internal fun attached() {
        app.scope.launch(Dispatchers.IO) { runCatching { store.purge(_settings.value.retentionDays) } }
        logger.start()
    }

    // -- marks

    override suspend fun mark(kind: PlaceKind, label: String?): PlaceMark {
        if (!SensorPermissions.hasLocation(app)) throw SensorException(SensorException.Reason.NO_PERMISSION)
        val loc = freshFix(20_000, maxAgeMs = 2 * 60_000L) ?: throw SensorException(SensorException.Reason.NO_FIX)
        val saved = withContext(Dispatchers.IO) {
            store.addMark(
                Mark(0, System.currentTimeMillis(), kind.toMarkKind(), label?.trim()?.takeIf { it.isNotEmpty() },
                    loc.latitude, loc.longitude, loc.takeIf { it.hasAccuracy() }?.accuracy),
            )
        }
        val address = address(loc.latitude, loc.longitude)
        if (address != null) withContext(Dispatchers.IO) { store.setAddress(saved.id, address) }
        _marksVersion.value++
        val done = saved.copy(address = address)
        share(done)
        return done.toPlace()
    }

    /** Queue a PLACE event (dropped unless the bridge shares places) and upload soon. */
    private fun share(m: Mark) {
        runCatching {
            if (app.bridge.record(SensorBridge.placeEvent(m))) BridgeWork.now(app)
        }.onFailure { Log.w(TAG, "place event: ${it.message}") }
    }

    // -- auto parking

    private fun onLogged(s: Sample) {
        if (!_settings.value.autoParking) return
        val p = synchronized(parking) { parking.onSample(s) } ?: return
        app.scope.launch(Dispatchers.IO) { runCatching { autoPark(p) }.onFailure { Log.w(TAG, "auto parking: ${it.message}") } }
    }

    private suspend fun autoPark(p: ParkingDetector.Proposal) {
        // The user said "ho parcheggiato" around the stop: theirs wins.
        val manual = store.marks(MarkKind.PARKING, limit = 1).firstOrNull()
        if (manual != null && manual.ts >= p.driveEnd - 5 * 60_000L) return
        val saved = store.addMark(Mark(0, p.ts, MarkKind.PARKING, null, p.lat, p.lon, p.accuracyM, auto = true))
        val address = address(p.lat, p.lon)
        if (address != null) store.setAddress(saved.id, address)
        _marksVersion.value++
        val done = saved.copy(address = address)
        share(done)
        notifyPlace(done.toPlace(), "Parking saved automatically", "Wrong? Delete it in Settings → Sensors & places.")
        Log.i(TAG, "auto parking after ${p.driveMs / 60_000} min drive")
    }

    override fun lastMark(kind: PlaceKind, label: String?): PlaceMark? {
        val all = store.marks(kind.toMarkKind())
        val want = label?.let(::loose)?.takeIf { it.isNotEmpty() } ?: return all.firstOrNull()?.toPlace()
        return (all.firstOrNull { loose(it.label.orEmpty()) == want }
            ?: all.firstOrNull { val l = loose(it.label.orEmpty()); l.isNotEmpty() && (l.contains(want) || want.contains(l)) })?.toPlace()
    }

    fun marks(): List<Mark> = store.marks()

    fun deleteMark(id: Long) { store.deleteMark(id); _marksVersion.value++ }

    override suspend fun relative(mark: PlaceMark): PlaceRelative {
        val here = (if (SensorPermissions.hasLocation(app)) freshFix(10_000, maxAgeMs = 3 * 60_000L) else null)
            ?: return PlaceRelative(mark, null, null)
        return PlaceRelative(
            mark,
            Geo.distanceM(here.latitude, here.longitude, mark.lat, mark.lon),
            Geo.bearingDeg(here.latitude, here.longitude, mark.lat, mark.lon),
        )
    }

    override fun reveal(mark: PlaceMark) =
        notifyPlace(mark, if (mark.kind == PlaceKind.PARKING) "Your car" else mark.label ?: "Place", null)

    private fun notifyPlace(mark: PlaceMark, title: String, sub: String?) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(PLACES_CHANNEL, "Places", NotificationManager.IMPORTANCE_DEFAULT))
        val name = mark.label ?: if (mark.kind == PlaceKind.PARKING) "Parking" else "Place"
        val geo = Uri.parse("geo:${mark.lat},${mark.lon}?q=${mark.lat},${mark.lon}(${Uri.encode(name)})")
        val open = PendingIntent.getActivity(
            app, mark.id.toInt(), Intent(Intent.ACTION_VIEW, geo).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            PLACES_NOTIFICATION,
            Notification.Builder(app, PLACES_CHANNEL)
                .setSmallIcon(R.drawable.ic_dialog_map)
                .setContentTitle(title)
                .setContentText(mark.address ?: "%.5f, %.5f".format(Locale.ROOT, mark.lat, mark.lon))
                .apply { sub?.let { setSubText(it) } }
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    // -- insights

    /** [from, to) for [range], in local days. */
    fun bounds(range: StatsRange, now: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        return when (range) {
            StatsRange.TODAY -> start(today) to now
            StatsRange.YESTERDAY -> start(today.minusDays(1)) to start(today)
            StatsRange.WEEK -> start(today.minusDays(6)) to now
            StatsRange.MONTH -> start(today.minusDays(29)) to now
        }
    }

    /** The analytics over [from, to) (off the main thread). */
    suspend fun insights(from: Long, to: Long): Insights = withContext(Dispatchers.Default) {
        val rows = withContext(Dispatchers.IO) { store.samples(from, to) }
        Analytics.insights(rows, from, to)
    }

    /** A named mark near [lat], [lon] (named places win), or null. */
    fun nameNear(lat: Double, lon: Double, marks: List<Mark>): String? =
        marks.filter { it.kind == MarkKind.PLACE && it.label != null }
            .minByOrNull { Geo.distanceM(lat, lon, it.lat, it.lon) }
            ?.takeIf { Geo.distanceM(lat, lon, it.lat, it.lon) <= Analytics.PLACE_MERGE_M }?.label

    private val addressCache = ConcurrentHashMap<String, String>()

    /** A reverse-geocoded address, cached per ~10 m. */
    suspend fun addressOf(lat: Double, lon: Double): String? {
        val key = "%.4f,%.4f".format(Locale.ROOT, lat, lon)
        addressCache[key]?.let { return it }
        return address(lat, lon)?.also { addressCache[key] = it }
    }

    override suspend fun summary(range: StatsRange): SensorSummary {
        val (from, to) = bounds(range)
        val r = insights(from, to)
        val marks = withContext(Dispatchers.IO) { store.marks(MarkKind.PLACE) }
        val places = r.places.take(5).mapIndexed { i, p ->
            val name = nameNear(p.lat, p.lon, marks)
            val home = p === r.home
            PlaceStat(name, if (name == null && !home && i < 3) addressOf(p.lat, p.lon) else null, p.lat, p.lon, p.dwellMs, p.visits, home)
        }
        val counter = app.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
        val steps = r.steps.takeIf { it > 0 || (counter && SensorPermissions.hasActivity(app)) }
        return SensorSummary(range, from, to, r.samples, r.distanceM, steps, r.walkingMs, r.vehicleMs, places)
    }

    // -- location helpers

    /** A fix no older than [maxAgeMs]: the logger's last one, the platform's last known, or a fresh request. */
    private suspend fun freshFix(timeoutMs: Long, maxAgeMs: Long): Location? {
        val now = System.currentTimeMillis()
        val lm = app.getSystemService(LocationManager::class.java) ?: return null
        val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        val current = providers.firstOrNull()?.let { p -> withTimeoutOrNull(timeoutMs) { current(lm, p) } }
        if (current != null) return current
        val logged = status.value.lastFix?.takeIf { now - it.ts < maxAgeMs && it.lat != null }?.let { s ->
            Location("log").apply { latitude = s.lat!!; longitude = s.lon!!; time = s.ts; s.accuracyM?.let { accuracy = it } }
        }
        return logged ?: providers.firstNotNullOfOrNull { p ->
            try { lm.getLastKnownLocation(p) } catch (_: SecurityException) { null }
        }?.takeIf { now - it.time < maxAgeMs }
    }

    private suspend fun current(lm: LocationManager, provider: String): Location? = suspendCancellableCoroutine { cont ->
        val cancel = CancellationSignal()
        cont.invokeOnCancellation { cancel.cancel() }
        try {
            lm.getCurrentLocation(provider, cancel, app.mainExecutor) { cont.resume(it) }
        } catch (_: SecurityException) {
            cont.resume(null)
        }
    }

    /** "Via Roma 12, Milano", or null (no geocoder, offline, timeout). */
    private suspend fun address(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        val a: Address = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<Address?> { cont ->
                try {
                    Geocoder(app, Locale.getDefault()).getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(list: MutableList<Address>) { if (cont.isActive) cont.resume(list.firstOrNull()) }
                        override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(null) }
                    })
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        } ?: return null
        val street = listOfNotNull(a.thoroughfare, a.subThoroughfare).joinToString(" ").ifBlank { null }
        return listOfNotNull(street, a.locality).joinToString(", ").ifBlank { a.getAddressLine(0) }
    }

    private fun PlaceKind.toMarkKind() = if (this == PlaceKind.PARKING) MarkKind.PARKING else MarkKind.PLACE

    private fun Mark.toPlace() = PlaceMark(id, if (kind == MarkKind.PARKING) PlaceKind.PARKING else PlaceKind.PLACE, label, ts, lat, lon, accuracyM, address, auto)

    private fun loose(s: String) = s.lowercase().trim().removePrefix("the ").removePrefix("il ").removePrefix("la ").removePrefix("lo ").removePrefix("l'").trim()

    companion object {
        private const val TAG = "SensorHost"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_RETENTION = "retention_days"
        private const val KEY_AUTO_PARKING = "auto_parking"
        private const val PLACES_CHANNEL = "pawn-places"
        private const val PLACES_NOTIFICATION = 52
    }
}

/** What sensor recording needs from the user. */
object SensorPermissions {
    val foreground = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun granted(context: Context, p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun hasLocation(context: Context) = foreground.any { granted(context, it) }
    fun hasFine(context: Context) = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
    fun hasBackground(context: Context) = granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    fun hasActivity(context: Context) = granted(context, Manifest.permission.ACTIVITY_RECOGNITION)
}
