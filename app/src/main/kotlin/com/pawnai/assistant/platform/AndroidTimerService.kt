package com.pawnai.assistant.platform

import android.R
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.pawn
import com.pawnai.assistant.sdk.TimerEvent
import com.pawnai.assistant.sdk.TimerInfo
import com.pawnai.assistant.sdk.TimerService
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-owned countdown timers: persisted, exact-alarm scheduled, HUD-driven via [timers], and
 * announced on fire via [events]. Survives process death and reboot (boot receiver reschedules).
 */
class AndroidTimerService(context: Context) : TimerService {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val alarmMgr = app.getSystemService(AlarmManager::class.java)
    private val nm = app.getSystemService(NotificationManager::class.java)
    private val lock = Any()
    private val store = ConcurrentHashMap<String, Stored>()

    private val _timers = MutableStateFlow<List<TimerInfo>>(emptyList())
    override val timers: StateFlow<List<TimerInfo>> = _timers.asStateFlow()
    private val _events = MutableSharedFlow<TimerEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<TimerEvent> = _events

    init {
        ensureChannels()
        synchronized(lock) {
            load()
            expireOverdueLocked()
            publishLocked()
            rescheduleAllLocked()
            refreshOngoingLocked()
        }
    }

    override fun list(): List<TimerInfo> = synchronized(lock) { store.values.map { it.toInfo() } }

    override fun find(idOrName: String?): TimerInfo? = synchronized(lock) {
        val live = store.values.map { it.toInfo() }
        if (idOrName == null) {
            val ringing = live.filter { it.ringing }
            if (ringing.size == 1) return ringing[0]
            if (ringing.isNotEmpty()) return null
            return live.singleOrNull()
        }
        val key = idOrName.trim().lowercase()
        live.filter { it.id == idOrName }.singleOrNull()?.let { return it }
        return live.filter { it.name?.lowercase() == key || it.label.lowercase() == key }.singleOrNull()
    }

    override suspend fun start(seconds: Int, name: String?, label: String?): TimerInfo? {
        if (seconds <= 0) return null
        val now = System.currentTimeMillis()
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
        val display = label?.trim()?.takeIf { it.isNotEmpty() } ?: cleanName ?: "Timer"
        val stored = Stored(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            label = display,
            totalSeconds = seconds,
            remainingSeconds = seconds,
            endsAtMillis = now + seconds * 1000L,
            paused = false,
            ringing = false,
            startedAtMillis = now,
        )
        synchronized(lock) {
            store[stored.id] = stored
            scheduleLocked(stored)
            persistLocked()
            publishLocked()
            refreshOngoingLocked()
        }
        Log.i(TAG, "started ${stored.id} ${seconds}s name=${stored.name}")
        return stored.toInfo()
    }

    override suspend fun cancel(idOrName: String?): TimerInfo? {
        val info = synchronized(lock) {
            val t = findLocked(idOrName) ?: return null
            cancelAlarmLocked(t.id)
            store.remove(t.id)
            persistLocked()
            publishLocked()
            refreshOngoingLocked()
            clearRingNotification(t.id)
            t.toInfo()
        }
        return info
    }

    override suspend fun pause(idOrName: String?): TimerInfo? = synchronized(lock) {
        val t = findLocked(idOrName) ?: return null
        if (t.paused || t.ringing) return null
        cancelAlarmLocked(t.id)
        val rem = t.remainingNow()
        val updated = t.copy(remainingSeconds = rem, endsAtMillis = null, paused = true)
        store[t.id] = updated
        persistLocked()
        publishLocked()
        refreshOngoingLocked()
        updated.toInfo()
    }

    override suspend fun resume(idOrName: String?): TimerInfo? = synchronized(lock) {
        val t = findLocked(idOrName) ?: return null
        if (!t.paused || t.ringing) return null
        val now = System.currentTimeMillis()
        val updated = t.copy(
            endsAtMillis = now + t.remainingSeconds * 1000L,
            paused = false,
        )
        store[t.id] = updated
        scheduleLocked(updated)
        persistLocked()
        publishLocked()
        refreshOngoingLocked()
        updated.toInfo()
    }

    override suspend fun add(seconds: Int, idOrName: String?): TimerInfo? {
        if (seconds <= 0) return null
        return synchronized(lock) {
            val t = findLocked(idOrName) ?: return null
            if (t.ringing) return null
            val rem = if (t.paused) t.remainingSeconds + seconds else t.remainingNow() + seconds
            val updated = t.copy(
                totalSeconds = t.totalSeconds + seconds,
                remainingSeconds = rem,
                endsAtMillis = if (t.paused) null else System.currentTimeMillis() + rem * 1000L,
            )
            store[t.id] = updated
            if (!updated.paused) {
                cancelAlarmLocked(t.id)
                scheduleLocked(updated)
            }
            persistLocked()
            publishLocked()
            refreshOngoingLocked()
            updated.toInfo()
        }
    }

    override suspend fun subtract(seconds: Int, idOrName: String?): TimerInfo? {
        if (seconds <= 0) return null
        return synchronized(lock) {
            val t = findLocked(idOrName) ?: return null
            if (t.ringing) return null
            val current = if (t.paused) t.remainingSeconds else t.remainingNow()
            val rem = (current - seconds).coerceAtLeast(1)
            val updated = t.copy(
                remainingSeconds = rem,
                endsAtMillis = if (t.paused) null else System.currentTimeMillis() + rem * 1000L,
            )
            store[t.id] = updated
            if (!updated.paused) {
                cancelAlarmLocked(t.id)
                scheduleLocked(updated)
            }
            persistLocked()
            publishLocked()
            refreshOngoingLocked()
            updated.toInfo()
        }
    }

    override suspend fun dismiss(idOrName: String?): TimerInfo? {
        val info = synchronized(lock) {
            val t = when {
                idOrName != null -> findLocked(idOrName)?.takeIf { it.ringing }
                else -> store.values.filter { it.ringing }.singleOrNull()
            } ?: return null
            cancelAlarmLocked(t.id)
            store.remove(t.id)
            persistLocked()
            publishLocked()
            refreshOngoingLocked()
            clearRingNotification(t.id)
            t.toInfo()
        }
        _events.tryEmit(TimerEvent.Dismissed(info.id))
        return info
    }

    /** Called by [TimerAlarmReceiver] when an exact alarm fires. */
    fun onAlarm(id: String) {
        val fired = synchronized(lock) {
            val t = store[id] ?: return
            if (t.ringing) return
            val updated = t.copy(remainingSeconds = 0, endsAtMillis = null, paused = false, ringing = true)
            store[id] = updated
            persistLocked()
            publishLocked()
            refreshOngoingLocked()
            postRingNotification(updated)
            updated.toInfo()
        }
        Log.i(TAG, "fired ${fired.id} ${fired.label}")
        _events.tryEmit(TimerEvent.Fired(fired))
    }

    /** Reschedule after boot / package replace. */
    fun rescheduleAll() = synchronized(lock) {
        expireOverdueLocked()
        rescheduleAllLocked()
        publishLocked()
        refreshOngoingLocked()
    }

    // --- internals ---

    private fun findLocked(idOrName: String?): Stored? {
        val live = store.values.toList()
        if (idOrName == null) {
            val ringing = live.filter { it.ringing }
            if (ringing.size == 1) return ringing[0]
            if (ringing.isNotEmpty()) return null
            return live.singleOrNull()
        }
        val key = idOrName.trim().lowercase()
        live.filter { it.id == idOrName }.singleOrNull()?.let { return it }
        return live.filter { it.name?.lowercase() == key || it.label.lowercase() == key }.singleOrNull()
    }

    private fun expireOverdueLocked() {
        val now = System.currentTimeMillis()
        for ((id, t) in store.toMap()) {
            if (!t.paused && !t.ringing && t.endsAtMillis != null && t.endsAtMillis <= now) {
                store[id] = t.copy(remainingSeconds = 0, endsAtMillis = null, ringing = true)
                postRingNotification(store[id]!!)
                _events.tryEmit(TimerEvent.Fired(store[id]!!.toInfo()))
            }
        }
    }

    private fun scheduleLocked(t: Stored) {
        val ends = t.endsAtMillis ?: return
        if (t.paused || t.ringing) return
        val pi = alarmPending(t.id)
        try {
            alarmMgr.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ends, pi)
        } catch (e: SecurityException) {
            Log.w(TAG, "exact alarm denied; falling back to setAndAllowWhileIdle", e)
            alarmMgr.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ends, pi)
        }
    }

    private fun cancelAlarmLocked(id: String) {
        alarmMgr.cancel(alarmPending(id))
    }

    private fun rescheduleAllLocked() {
        for (t in store.values) {
            if (!t.paused && !t.ringing && t.endsAtMillis != null) scheduleLocked(t)
        }
    }

    private fun alarmPending(id: String): PendingIntent {
        val intent = Intent(app, TimerAlarmReceiver::class.java)
            .setAction(ACTION_FIRE)
            .putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(
            app, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun publishLocked() {
        _timers.value = store.values.map { it.toInfo() }.sortedBy { it.endsAtMillis ?: Long.MAX_VALUE }
    }

    private fun persistLocked() {
        val arr = JSONArray()
        for (t in store.values) arr.put(t.toJson())
        prefs.edit().putString(KEY_TIMERS, arr.toString()).apply()
    }

    private fun load() {
        store.clear()
        val raw = prefs.getString(KEY_TIMERS, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val t = Stored.fromJson(arr.getJSONObject(i))
                store[t.id] = t
            }
        }.onFailure { Log.w(TAG, "failed to load timers", it) }
    }

    private fun ensureChannels() {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ONGOING, "Active timers", NotificationManager.IMPORTANCE_LOW),
        )
        val ring = NotificationChannel(CHANNEL_RING, "Timer alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            setBypassDnd(true)
        }
        nm.createNotificationChannel(ring)
    }

    private fun refreshOngoingLocked() {
        val active = store.values.filter { !it.ringing }
        if (active.isEmpty()) {
            nm.cancel(ONGOING_ID)
            return
        }
        val lines = active.map { t ->
            val rem = if (t.paused) t.remainingSeconds else t.remainingNow()
            val state = if (t.paused) "paused" else formatRemain(rem)
            "${t.label}: $state"
        }
        val openIntent = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (active.size == 1) openIntent.putExtra(EXTRA_ID, active.first().id)
        val open = PendingIntent.getActivity(
            app, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(app, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_menu_recent_history)
            .setContentTitle(if (active.size == 1) active.first().label else "${active.size} timers")
            .setContentText(lines.first())
            .setStyle(Notification.InboxStyle().also { lines.forEach(it::addLine) })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(ONGOING_ID, n)
    }

    private fun postRingNotification(t: Stored) {
        val open = PendingIntent.getActivity(
            app, t.id.hashCode(),
            Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_ID, t.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismiss = PendingIntent.getBroadcast(
            app, t.id.hashCode() + 1,
            Intent(app, TimerAlarmReceiver::class.java).setAction(ACTION_DISMISS).putExtra(EXTRA_ID, t.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(app, CHANNEL_RING)
            .setSmallIcon(R.drawable.ic_lock_idle_alarm)
            .setContentTitle(t.label)
            .setContentText("Timer finished")
            .setContentIntent(open)
            .setDeleteIntent(dismiss)
            .addAction(Notification.Action.Builder(null, "Dismiss", dismiss).build())
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setOngoing(true)
            .build()
        nm.notify(ringNotifyId(t.id), n)
    }

    private fun clearRingNotification(id: String) = nm.cancel(ringNotifyId(id))

    private fun ringNotifyId(id: String) = RING_BASE + (id.hashCode() and 0xFFFF)

    private data class Stored(
        val id: String,
        val name: String?,
        val label: String,
        val totalSeconds: Int,
        val remainingSeconds: Int,
        val endsAtMillis: Long?,
        val paused: Boolean,
        val ringing: Boolean,
        val startedAtMillis: Long,
    ) {
        fun remainingNow(): Int {
            if (paused || ringing || endsAtMillis == null) return remainingSeconds
            return ((endsAtMillis - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
        }

        fun toInfo() = TimerInfo(
            id = id,
            name = name,
            label = label,
            totalSeconds = totalSeconds,
            remainingSeconds = remainingNow(),
            endsAtMillis = endsAtMillis,
            paused = paused,
            ringing = ringing,
            startedAtMillis = startedAtMillis,
        )

        fun toJson() = JSONObject().apply {
            put("id", id)
            put("name", name ?: JSONObject.NULL)
            put("label", label)
            put("totalSeconds", totalSeconds)
            put("remainingSeconds", remainingSeconds)
            put("endsAtMillis", endsAtMillis ?: JSONObject.NULL)
            put("paused", paused)
            put("ringing", ringing)
            put("startedAtMillis", startedAtMillis)
        }

        companion object {
            fun fromJson(o: JSONObject) = Stored(
                id = o.getString("id"),
                name = if (o.isNull("name")) null else o.optString("name").takeIf { it.isNotEmpty() },
                label = o.getString("label"),
                totalSeconds = o.getInt("totalSeconds"),
                remainingSeconds = o.getInt("remainingSeconds"),
                endsAtMillis = if (o.isNull("endsAtMillis")) null else o.optLong("endsAtMillis").takeIf { it > 0 },
                paused = o.optBoolean("paused"),
                ringing = o.optBoolean("ringing"),
                startedAtMillis = o.optLong("startedAtMillis", System.currentTimeMillis()),
            )
        }
    }

    companion object {
        private const val TAG = "AndroidTimer"
        private const val PREFS = "pawn_timers"
        private const val KEY_TIMERS = "timers"
        const val ACTION_FIRE = "com.pawnai.assistant.TIMER_FIRE"
        const val ACTION_DISMISS = "com.pawnai.assistant.TIMER_DISMISS"
        const val EXTRA_ID = "timer_id"
        private const val CHANNEL_ONGOING = "pawn-timers"
        private const val CHANNEL_RING = "pawn-timer-alerts"
        private const val ONGOING_ID = 4200
        private const val RING_BASE = 4300

        fun formatRemain(seconds: Int): String {
            val h = seconds / 3600
            val m = (seconds % 3600) / 60
            val s = seconds % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
        }
    }
}

/** Exact-alarm fire + notification dismiss → [AndroidTimerService]. */
class TimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? AppContainer ?: return
        val id = intent.getStringExtra(AndroidTimerService.EXTRA_ID) ?: return
        when (intent.action) {
            AndroidTimerService.ACTION_FIRE -> app.timers.onAlarm(id)
            AndroidTimerService.ACTION_DISMISS -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        app.timers.dismiss(id)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}

/** After reboot, restore exact alarms from persisted state. */
class TimerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        val app = context.applicationContext as? AppContainer ?: return
        app.timers.rescheduleAll()
        Log.i("AndroidTimer", "rescheduled after ${intent.action}")
    }
}
