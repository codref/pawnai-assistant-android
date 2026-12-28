package com.pawnai.assistant.alerts

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.util.Log
import com.pawnai.assistant.AppContainer
import com.pawnai.assistant.bridge.BridgeWork
import com.pawnai.assistant.phonebridge.Alert
import com.pawnai.assistant.phonebridge.AlertBook
import com.pawnai.assistant.phonebridge.AlertFeed
import com.pawnai.assistant.phonebridge.AlertOp
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import com.pawnai.assistant.platform.sayAloud
import com.pawnai.assistant.recorder.ambient.AmbientState.FAILED
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.skills.calls.CallBrief
import com.pawnai.assistant.skills.calls.CallDesk
import com.pawnai.assistant.skills.pawn.PawnServerClient
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Reminders and call briefings this phone rings by itself (pawnai docs/PHONE_BRIDGE.md "Alerts"): a
 * push may never arrive on a phone that kills background apps, so what is coming is copied here
 * ([sync]) and set as exact alarms. When one goes off the server is asked whether another device took
 * it; with no answer it rings. What the user does offline is sent at the next sync.
 */
class AlertDesk(private val app: AppContainer) : CallDesk {
    private val prefs = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val notes = AlertNotifications(app)
    private val lock = Any()
    private val syncing = Mutex()
    private val _book = MutableStateFlow(AlertBook.decode(prefs.getString(KEY_BOOK, null)).prune(System.currentTimeMillis()))
    val book: StateFlow<AlertBook> = _book.asStateFlow()

    /** [ring]: go off on this phone; [aloud]: also say it. */
    data class Settings(val ring: Boolean = true, val aloud: Boolean = true)
    private val _settings = MutableStateFlow(Settings(prefs.getBoolean(KEY_RING, true), prefs.getBoolean(KEY_ALOUD, true)))
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    /** What the lists cannot show: never read yet, old server, not reachable. */
    enum class Sync { NEVER, OK, UNSUPPORTED, FAILED }
    private val _sync = MutableStateFlow(Sync.NEVER)
    val sync: StateFlow<Sync> = _sync.asStateFlow()
    @Volatile private var lastSync = 0L

    /** What a call's card is busy with, by alert key. */
    data class CardState(val writing: Boolean = false, val session: String = "", val error: String = "")
    private val _cards = MutableStateFlow<Map<String, CardState>>(emptyMap())
    val cards: StateFlow<Map<String, CardState>> = _cards.asStateFlow()

    /** Pawn may leave ringing to this phone. */
    val capable: Boolean get() = settings.value.ring && notes.allowed && alarms.canScheduleExactAlarms()
    val notificationsAllowed: Boolean get() = notes.allowed

    init { schedule() }

    fun update(f: (Settings) -> Settings) {
        val s = f(_settings.value)
        prefs.edit().putBoolean(KEY_RING, s.ring).putBoolean(KEY_ALOUD, s.aloud).apply()
        _settings.value = s
        schedule()
        if (app.bridgeSettings.current.registered) BridgeWork.now(app) // tells the server who rings
    }

    private fun edit(f: (AlertBook) -> AlertBook): AlertBook = synchronized(lock) {
        val new = f(_book.value)
        if (new != _book.value) {
            _book.value = new
            prefs.edit().putString(KEY_BOOK, new.encode()).apply()
        }
        schedule()
        new
    }

    // ── With the server ───────────────────────────────────────────────────────

    /** Copies what is coming. Best effort; [minAgeMs] skips a copy that is fresh enough. */
    suspend fun sync(minAgeMs: Long = 0) {
        if (!app.device.linked) return
        syncing.withLock {
            val age = System.currentTimeMillis() - lastSync
            if (age < minAgeMs || (_sync.value == Sync.UNSUPPORTED && age < RETRY_OLD_SERVER_MS)) return
            try {
                for (op in _book.value.ops) send(op)
                val feed = AlertFeed.of(app.device.get("/alerts?hours=24"))
                val now = System.currentTimeMillis()
                val old = _book.value
                edit { it.merge(feed, now) }
                // Done or moved on another device: its notification has nothing left to ask.
                old.alerts.filter { a -> a.state == Alert.State.RUNG && _book.value[a.key]?.state != Alert.State.RUNG }.forEach { notes.cancel(it.key) }
                _sync.value = Sync.OK
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                val missing = (e as? PhoneBridgeException)?.code in setOf(404, 405, 501)
                _sync.value = if (missing) Sync.UNSUPPORTED else Sync.FAILED
                Log.i(TAG, "not synced: ${e.message}")
            }
            lastSync = System.currentTimeMillis()
        }
    }

    private suspend fun send(op: AlertOp) {
        try {
            val until = op.until
            if (until == null) app.device.post("/reminders/${op.id}/done")
            else app.device.post("/reminders/${op.id}/snooze", buildJsonObject { put("remind_at", Instant.ofEpochMilli(until).toString()) })
        } catch (e: PhoneBridgeException) {
            if (e.code != 404 && e.code != 409 && e.code != 422) throw e // gone or refused: nothing to insist on
        }
        edit { it.sent(op) }
    }

    fun syncSoon(minAgeMs: Long = 0) { app.scope.launch { sync(minAgeMs) } }

    // ── Alarms ────────────────────────────────────────────────────────────────

    /** One alarm, for whatever comes first. */
    fun schedule() {
        val fire = PendingIntent.getBroadcast(
            app, 0, Intent(app, AlertReceiver::class.java).setAction(AlertReceiver.FIRE), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val next = if (settings.value.ring) _book.value.next() else null
        if (next == null) { alarms.cancel(fire); return }
        val at = maxOf(next, System.currentTimeMillis() + 500)
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
        } catch (e: SecurityException) {
            Log.w(TAG, "exact alarm denied: ${e.message}")
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
        }
    }

    /** The alarm went off ([AlertReceiver]). */
    suspend fun fire() {
        val now = System.currentTimeMillis()
        val said = mutableListOf<String>()
        val lang = app.language.prior()
        for (a in _book.value.prune(now).due(now)) {
            val late = a.kind == Alert.Kind.CALL && now - a.start > CALL_LATE_MS
            val ring = !late && claim(a)
            edit { it.wentOff(a.key, ring) }
            Log.i(TAG, "${a.kind.name.lowercase()} due, ring=$ring")
            if (!ring) continue
            val quiet = app.recorder.status.value.recording
            when (a.kind) {
                Alert.Kind.REMINDER -> {
                    notes.reminder(a, quiet)
                    said += if (lang.canonical == Lang.IT) "Promemoria: ${a.text}." else "Reminder: ${a.text}."
                }
                Alert.Kind.CALL -> {
                    val brief = brief(a) ?: continue
                    notes.call(a, brief, quiet)
                    said += brief.sentence(ZonedDateTime.now(), lang)
                }
            }
        }
        schedule()
        if (said.isNotEmpty() && maySpeak()) sayAloud(said.joinToString(" "), lang)
    }

    private suspend fun sayAloud(text: String, lang: Lang) = runCatching { app.sayAloud(text, lang, SPEAK_MAX_MS) }

    /** Never into a recording or a phone call, and not when the phone is silenced. */
    private fun maySpeak(): Boolean {
        val audio = app.getSystemService(AudioManager::class.java)
        return settings.value.aloud && !app.recorder.status.value.recording &&
            (audio.mode == AudioManager.MODE_NORMAL || app.session.running) && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    /** False when another device has it. With no quick answer it rings: twice is better than not at all. */
    private suspend fun claim(a: Alert): Boolean {
        if (!app.device.linked) return true
        val asked = app.scope.async {
            runCatching {
                app.device.post("/alerts/claim", buildJsonObject {
                    put("kind", a.kind.name.lowercase()); put("id", a.id); put("start_key", a.startKey)
                })["ring"]?.jsonPrimitive?.booleanOrNull
            }.getOrNull()
        }
        return withTimeoutOrNull(CLAIM_MS) { asked.await() } ?: true
    }

    // ── What the user does ────────────────────────────────────────────────────

    fun done(id: String) {
        val key = _book.value.reminders.firstOrNull { it.id == id }?.key
        edit { it.done(id) }
        key?.let(notes::cancel)
        syncSoon()
    }

    fun snooze(key: String, until: Long) {
        edit { it.snooze(key, until) }
        notes.cancel(key)
        if (_book.value.ops.isNotEmpty()) syncSoon()
    }

    fun close(key: String) {
        edit { it.close(key) }
        notes.cancel(key)
        _cards.update { it - key }
    }

    /** Calls whose card is up; those that are over leave. */
    fun prune() { edit { it.prune(System.currentTimeMillis()) } }

    fun brief(a: Alert): CallBrief? = a.brief?.let { CallBrief.of(it, startKey = a.startKey) }

    /** The planned call a take started now would belong to: running, or about to start. */
    fun current(now: Long = System.currentTimeMillis()): Pair<Alert, CallBrief>? = _book.value.calls
        .filter { it.start - CURRENT_BEFORE_MS <= now && now < it.over }
        .let { near -> near.lastOrNull { it.start <= now } ?: near.firstOrNull() }
        ?.let { a -> brief(a)?.let { a to it } }

    /** Records the call as `Title YYYY-MM-DD` (or takes the running take as it), linked to its event. Call it from the foreground. */
    suspend fun record(key: String) {
        val a = _book.value[key] ?: return
        val brief = brief(a) ?: return
        app.insights.event(brief.eventId)
        val label = try {
            app.recorder.start(brief.session).label
        } catch (e: RecorderException) {
            if (e.reason != RecorderException.Reason.ALREADY_RECORDING) {
                app.insights.event("")
                card(key) { it.copy(error = e.message ?: "recording not started") }
                return
            }
            app.recorder.status.value.label
        }
        notes.cancel(key)
        card(key) { it.copy(session = label, error = "") }
        linked(brief.eventId, label, key)
    }

    /** Tells the planner which session belongs to the event. */
    fun linked(eventId: String, label: String, key: String) {
        if (eventId.isEmpty() || label.isEmpty()) return
        app.scope.launch {
            for (attempt in 1..3) {
                val failed = runCatching { planner { linkEvent(eventId, label) } }.exceptionOrNull() ?: return@launch
                Log.w(TAG, "link $attempt/3: ${failed.message}")
                if (attempt == 3) card(key) { it.copy(error = "recorded, but not linked to the event: ${failed.message}") }
                else delay(5_000L * attempt)
            }
        }
    }

    private fun card(key: String, f: (CardState) -> CardState) = _cards.update { it + (key to f(it[key] ?: CardState())) }

    // ── The planner (CallDesk) ────────────────────────────────────────────────

    override val configured: Boolean get() = app.server.configured

    private suspend fun <T> planner(block: PawnServerClient.() -> T): T = withContext(Dispatchers.IO) {
        if (!configured) throw IOException("Pawn server not set up")
        PawnServerClient(app.server.url, app.server.token, 20_000).block()
    }

    override suspend fun upcoming(today: LocalDate): List<CallBrief> =
        planner { events(today.toString(), today.plusDays(1).toString()) }.mapNotNull { CallBrief.ofEvent(it) }.sortedBy { it.start }

    override fun show(brief: CallBrief) { edit { it.show(alert(brief)) } }

    override fun prepare(brief: CallBrief) {
        val key = alert(brief).key
        if (_cards.value[key]?.writing == true) return
        card(key) { it.copy(writing = true, error = "") }
        app.scope.launch {
            val prep = try {
                planner { prepareEvent(brief.eventId) }
                withTimeoutOrNull(PREP_WAIT_MS) {
                    var text = ""
                    while (text.isBlank()) {
                        delay(PREP_POLL_MS)
                        text = upcoming(LocalDate.now()).firstOrNull { it.eventId == brief.eventId }?.prep.orEmpty()
                    }
                    text
                }
            } catch (e: IOException) {
                Log.w(TAG, "no prep: ${e.message}")
                null
            }
            if (prep != null) edit { it.withPrep(key, prep) }
            card(key) { it.copy(writing = false, error = if (prep == null) "The notes could not be written." else it.error) }
        }
    }

    private fun alert(b: CallBrief) = Alert(
        Alert.Kind.CALL, b.eventId, at = b.start.toInstant().toEpochMilli(), text = b.title, startKey = b.startKey,
        start = b.start.toInstant().toEpochMilli(), over = b.over.toInstant().toEpochMilli(),
        brief = buildJsonObject {
            fun list(key: String, of: List<String>) = put(key, JsonArray(of.map(::JsonPrimitive)))
            put("event_id", b.eventId); put("title", b.title); put("start", b.start.toOffsetDateTime().toString())
            b.end?.let { put("end", it.toOffsetDateTime().toString()) }
            list("attendees", b.attendees); list("topics", b.topics); list("commitments", b.commitments)
            put("prep", b.prep); put("join_url", b.joinUrl)
        },
    )

    companion object {
        /** What the phone says it can do, next to its live tools. */
        const val CAPABILITY = "local_alerts"
        const val CALL_SNOOZE_MS = 5 * 60_000L
        private const val TAG = "PawnAlerts"
        private const val KEY_BOOK = "book"
        private const val KEY_RING = "ring"
        private const val KEY_ALOUD = "aloud"
        private const val RETRY_OLD_SERVER_MS = 3_600_000L
        private const val CALL_LATE_MS = 5 * 60_000L
        private const val CURRENT_BEFORE_MS = 30 * 60_000L
        private const val CLAIM_MS = 4_000L
        /** With [CLAIM_MS], inside what a receiver may take. */
        private const val SPEAK_MAX_MS = 20_000L
        private const val PREP_POLL_MS = 10_000L
        private const val PREP_WAIT_MS = 300_000L
    }
}
