package com.pawnai.assistant

import android.app.Application
import android.util.Log
import com.pawnai.assistant.bridge.WakeLinkWork
import com.pawnai.assistant.platform.TimerAlerts
import com.pawnai.assistant.recorder.RecorderLog

class PawnApp : Application() {
    val container by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // The recorder module (plain JVM) logs through this: upload, queue setup and publish lines under PawnRecorder.
        RecorderLog.sink = RecorderLog.Sink { level, msg, err ->
            when (level) {
                RecorderLog.Level.INFO -> Log.i("PawnRecorder", msg, err)
                RecorderLog.Level.WARN -> Log.w("PawnRecorder", msg, err)
                RecorderLog.Level.ERROR -> Log.e("PawnRecorder", msg, err)
            }
        }
        // Eager timer store + fire announcements (also reschedules alarms after process start).
        container.timers
        TimerAlerts.start(container)
        // The same for reminders and calls: their alarm is set again, then the list is read.
        container.alerts.syncSoon()
        // Collectors + periodic upload only when the user switched the bridge on (off by default).
        if (container.bridgeSettings.current.enabled) container.bridge.onAppStart()
        if (container.link.shareWakeClips || container.link.useServerModel) WakeLinkWork.now(this)
    }
}
