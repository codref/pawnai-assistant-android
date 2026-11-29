package com.pawnai.assistant.testkit

import com.pawnai.assistant.sdk.HandsFreeControl
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.PhoneBridgeControl
import com.pawnai.assistant.sdk.PhoneShareStatus
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.TimerEvent
import com.pawnai.assistant.sdk.TimerInfo
import com.pawnai.assistant.sdk.TimerService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** A [SkillContext] for unit tests: fixed clock, recorded announcements and timers. */
class FakeSkillContext(
    override val lang: Lang = Lang.IT,
    override val clock: Clock = Clock.fixed(Instant.parse("2026-11-23T13:05:00Z"), ZoneId.of("Europe/Rome")),
    private val manifests: List<SkillManifest> = emptyList(),
    val timers: FakeTimerService = FakeTimerService(clock),
    val handsFree: FakeHandsFree = FakeHandsFree(),
    val phone: FakePhoneBridge = FakePhoneBridge(),
    override val services: Services = Services.of(
        TimerService::class to timers, HandsFreeControl::class to handsFree, PhoneBridgeControl::class to phone,
    ),
) : SkillContext {
    val announcements = mutableListOf<String>()
    override fun skills() = manifests
    override fun announce(text: String) { announcements += text }
}

/** In-memory [TimerService] for unit tests. */
class FakeTimerService(
    private val clock: Clock = Clock.systemUTC(),
    var accept: Boolean = true,
) : TimerService {
    private val store = mutableListOf<TimerInfo>()
    private val _timers = MutableStateFlow<List<TimerInfo>>(emptyList())
    override val timers: StateFlow<List<TimerInfo>> = _timers.asStateFlow()
    private val _events = MutableSharedFlow<TimerEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<TimerEvent> = _events

    /** Legacy test helper: (seconds, label) pairs from successful [start] calls. */
    val started = mutableListOf<Pair<Int, String>>()

    override fun list(): List<TimerInfo> = store.map { live(it) }

    override fun find(idOrName: String?): TimerInfo? {
        val live = list()
        if (idOrName == null) {
            val ringing = live.filter { it.ringing }
            if (ringing.size == 1) return ringing[0]
            if (ringing.isNotEmpty()) return null
            return live.singleOrNull()
        }
        val key = idOrName.trim().lowercase()
        val byId = live.filter { it.id == idOrName }
        if (byId.size == 1) return byId[0]
        val byName = live.filter { it.name?.lowercase() == key || it.label.lowercase() == key }
        return byName.singleOrNull()
    }

    override suspend fun start(seconds: Int, name: String?, label: String?): TimerInfo? {
        if (!accept || seconds <= 0) return null
        val now = clock.millis()
        val cleanName = name?.takeIf { it.isNotBlank() }
        val display = label?.takeIf { it.isNotBlank() } ?: cleanName ?: "Timer"
        val t = TimerInfo(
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
        store += t
        started += seconds to display
        publish()
        return t
    }

    override suspend fun cancel(idOrName: String?): TimerInfo? {
        val t = find(idOrName) ?: return null
        store.removeAll { it.id == t.id }
        publish()
        return live(t).copy(remainingSeconds = 0, endsAtMillis = null, paused = false, ringing = false)
    }

    override suspend fun pause(idOrName: String?): TimerInfo? {
        val t = find(idOrName) ?: return null
        if (t.paused || t.ringing) return null
        val rem = live(t).remainingSeconds
        replace(t.id) { it.copy(remainingSeconds = rem, endsAtMillis = null, paused = true) }
        return find(t.id)
    }

    override suspend fun resume(idOrName: String?): TimerInfo? {
        val t = find(idOrName) ?: return null
        if (!t.paused || t.ringing) return null
        val now = clock.millis()
        replace(t.id) {
            it.copy(endsAtMillis = now + it.remainingSeconds * 1000L, paused = false)
        }
        return find(t.id)
    }

    override suspend fun add(seconds: Int, idOrName: String?): TimerInfo? {
        if (seconds <= 0) return null
        val t = find(idOrName) ?: return null
        if (t.ringing) return null
        replace(t.id) {
            val rem = if (it.paused) it.remainingSeconds + seconds
            else live(it).remainingSeconds + seconds
            it.copy(
                totalSeconds = it.totalSeconds + seconds,
                remainingSeconds = rem,
                endsAtMillis = if (it.paused) null else clock.millis() + rem * 1000L,
            )
        }
        return find(t.id)
    }

    override suspend fun subtract(seconds: Int, idOrName: String?): TimerInfo? {
        if (seconds <= 0) return null
        val t = find(idOrName) ?: return null
        if (t.ringing) return null
        replace(t.id) {
            val current = if (it.paused) it.remainingSeconds else live(it).remainingSeconds
            val rem = (current - seconds).coerceAtLeast(1)
            it.copy(
                remainingSeconds = rem,
                endsAtMillis = if (it.paused) null else clock.millis() + rem * 1000L,
            )
        }
        return find(t.id)
    }

    override suspend fun dismiss(idOrName: String?): TimerInfo? {
        val live = list()
        val t = when {
            idOrName != null -> find(idOrName)?.takeIf { it.ringing }
            else -> live.filter { it.ringing }.singleOrNull()
        } ?: return null
        store.removeAll { it.id == t.id }
        publish()
        _events.tryEmit(TimerEvent.Dismissed(t.id))
        return t
    }

    /** Test helper: mark a timer as ringing and emit [TimerEvent.Fired]. */
    suspend fun fire(id: String): TimerInfo? {
        val t = store.firstOrNull { it.id == id } ?: return null
        replace(id) { it.copy(remainingSeconds = 0, endsAtMillis = null, paused = false, ringing = true) }
        val fired = find(id)!!
        _events.emit(TimerEvent.Fired(fired))
        return fired
    }

    private fun live(t: TimerInfo): TimerInfo {
        val ends = t.endsAtMillis
        if (t.paused || t.ringing || ends == null) return t
        val rem = ((ends - clock.millis()) / 1000L).toInt().coerceAtLeast(0)
        return t.copy(remainingSeconds = rem)
    }

    private fun replace(id: String, transform: (TimerInfo) -> TimerInfo) {
        val i = store.indexOfFirst { it.id == id }
        if (i >= 0) store[i] = transform(store[i])
        publish()
    }

    private fun publish() {
        _timers.value = store.map { live(it) }
    }
}

class FakeHandsFree(var on: Boolean = false, var allowOn: Boolean = true) : HandsFreeControl {
    override fun isOn() = on
    override fun set(on: Boolean): Boolean {
        if (on && !allowOn) return false
        this.on = on
        return true
    }
}

class FakePhoneBridge(
    var registered: Boolean = true,
    var enabled: Boolean = false,
    val categories: MutableSet<String> = mutableSetOf(),
    /** Categories that can be turned on (the others miss a permission). */
    var allowed: Set<String> = PhoneBridgeControl.CATEGORIES.toSet(),
) : PhoneBridgeControl {
    override fun status() = PhoneShareStatus(registered, enabled, categories.toSet())
    override fun setEnabled(on: Boolean): Boolean {
        if (on && !registered) return false
        enabled = on
        return true
    }
    override fun setCategory(category: String, on: Boolean): Boolean {
        if (on && (!registered || category !in allowed)) return false
        if (on) categories += category else categories -= category
        return true
    }
}
