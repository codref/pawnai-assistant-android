package com.pawnai.assistant.ui.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.delay

/** The wall clock, ticking every [everyMs] while on screen. */
@Composable
internal fun rememberNow(everyMs: Long = 1_000): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(everyMs) { while (true) { now = System.currentTimeMillis(); delay(everyMs - now % everyMs) } }
    return now
}

/** "17:00", "tomorrow 09:00", "Mon 5 Jan 09:00". */
internal fun alertTime(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(at).atZone(zone)
    val clock = "%02d:%02d".format(t.hour, t.minute)
    return when (ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), t.toLocalDate())) {
        0L -> clock
        1L -> "tomorrow $clock"
        -1L -> "yesterday $clock"
        else -> t.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) + " $clock"
    }
}

/** "in 9:41", "now", "4 min in". */
internal fun countdown(start: Long, now: Long): String {
    val s = (start - now) / 1000
    return when {
        s >= 3600 -> "in ${s / 3600} h ${s % 3600 / 60} min"
        s > 0 -> "in %d:%02d".format(s / 60, s % 60)
        s > -60 -> "now"
        else -> "${-s / 60} min in"
    }
}

/** Tomorrow at 9:00, for "snooze until tomorrow". */
internal fun tomorrowMorning(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
