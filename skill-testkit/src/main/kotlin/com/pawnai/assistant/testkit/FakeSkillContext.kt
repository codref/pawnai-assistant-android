package com.pawnai.assistant.testkit

import com.pawnai.assistant.sdk.HandsFreeControl
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillContext
import com.pawnai.assistant.sdk.SkillManifest
import com.pawnai.assistant.sdk.TimerService
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** A [SkillContext] for unit tests: fixed clock, recorded announcements and timers. */
class FakeSkillContext(
    override val lang: Lang = Lang.IT,
    override val clock: Clock = Clock.fixed(Instant.parse("2026-11-23T13:05:00Z"), ZoneId.of("Europe/Rome")),
    private val manifests: List<SkillManifest> = emptyList(),
    val timers: FakeTimerService = FakeTimerService(),
    val handsFree: FakeHandsFree = FakeHandsFree(),
    override val services: Services = Services.of(TimerService::class to timers, HandsFreeControl::class to handsFree),
) : SkillContext {
    val announcements = mutableListOf<String>()
    override fun skills() = manifests
    override fun announce(text: String) { announcements += text }
}

class FakeTimerService(var accept: Boolean = true) : TimerService {
    val started = mutableListOf<Pair<Int, String>>()
    override suspend fun startTimer(seconds: Int, label: String): Boolean {
        if (accept) started += seconds to label
        return accept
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
