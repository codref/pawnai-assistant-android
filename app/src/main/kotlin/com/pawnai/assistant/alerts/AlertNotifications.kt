package com.pawnai.assistant.alerts

import android.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.util.Log
import com.pawnai.assistant.MainActivity
import com.pawnai.assistant.phonebridge.Alert
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.skills.calls.CallBrief

/** The notifications of [AlertDesk]: what it is, and what to do about it without opening the app. */
internal class AlertNotifications(private val app: Context) {
    private val nm = app.getSystemService(NotificationManager::class.java)

    init {
        val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        nm.createNotificationChannel(NotificationChannel(LOUD, "Reminders and calls", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), sound)
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(SILENT, "Reminders and calls while recording", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
        })
    }

    val allowed: Boolean get() = nm.areNotificationsEnabled()

    /** [quiet]: a recording runs, and a ring would end up in it. */
    fun reminder(a: Alert, quiet: Boolean) = post(
        a, base(a, quiet, ICON_REMINDER).setContentTitle(a.text).setContentText("Reminder · " + clock(a.at)).setCategory(Notification.CATEGORY_REMINDER)
            .setStyle(Notification.BigTextStyle().bigText(a.text).setSummaryText("Reminder"))
            .setContentIntent(open(a, Intent().putExtra(EXTRA_REMINDERS, true)))
            .addAction(action("Done", a, AlertReceiver.DONE))
            .addAction(action("10 min", a, AlertReceiver.SNOOZE, 10))
            .addAction(action("1 hour", a, AlertReceiver.SNOOZE, 60)),
    )

    fun call(a: Alert, brief: CallBrief, quiet: Boolean) {
        val lines = listOfNotNull(
            brief.people(Lang.EN, limit = 4).takeIf { it.isNotEmpty() }?.let { "With $it" },
            brief.topics.takeIf { it.isNotEmpty() }?.joinToString(", ", "About "),
        ) + brief.commitments.map { "• $it" } + listOfNotNull(brief.prep.takeIf { it.isNotBlank() })
        val builder = base(a, quiet, ICON_CALL).setContentTitle(brief.title).setContentText(lines.firstOrNull() ?: ("Starts at " + clock(a.start)))
            .setCategory(Notification.CATEGORY_EVENT)
            .setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n").ifEmpty { "Starts at " + clock(a.start) }))
            .setWhen(a.start).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            .setTimeoutAfter((a.over - System.currentTimeMillis()).coerceAtLeast(1_000))
            .setContentIntent(open(a, Intent()))
        if (brief.joinUrl.isNotEmpty()) {
            val join = PendingIntent.getActivity(
                app, code(a, 5), Intent(Intent.ACTION_VIEW, Uri.parse(brief.joinUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(null, "Join", join).build())
        }
        // Through the activity: Android gives the microphone to an app in front only.
        builder.addAction(Notification.Action.Builder(null, "Record", open(a, Intent().putExtra(EXTRA_RECORD, a.key), 6)).build())
        builder.addAction(action("5 min", a, AlertReceiver.SNOOZE, 5))
        post(a, builder)
    }

    fun cancel(key: String) = nm.cancel(key, ID)

    private fun base(a: Alert, quiet: Boolean, icon: Int) = Notification.Builder(app, if (quiet) SILENT else LOUD)
        .setSmallIcon(icon).setColor(ACCENT).setAutoCancel(true)
        .setDeleteIntent(if (a.kind == Alert.Kind.CALL) broadcast(a, AlertReceiver.CLOSE, 0, 7) else null)

    private fun post(a: Alert, n: Notification.Builder) {
        try {
            nm.notify(a.key, ID, n.build())
        } catch (e: SecurityException) {
            Log.w("PawnAlerts", "not shown: ${e.message}")
        }
    }

    private fun action(label: String, a: Alert, what: String, minutes: Int = 0) =
        Notification.Action.Builder(null, label, broadcast(a, what, minutes, minutes + 10)).build()

    private fun broadcast(a: Alert, what: String, minutes: Int, slot: Int) = PendingIntent.getBroadcast(
        app, code(a, slot),
        Intent(app, AlertReceiver::class.java).setAction(what).putExtra(AlertReceiver.KEY, a.key).putExtra(AlertReceiver.ID, a.id).putExtra(AlertReceiver.MINUTES, minutes),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun open(a: Alert, extras: Intent, slot: Int = 0) = PendingIntent.getActivity(
        app, code(a, slot),
        Intent(app, MainActivity::class.java).putExtras(extras).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun code(a: Alert, slot: Int) = a.key.hashCode() * 31 + slot

    companion object {
        /** Extras of [MainActivity]: show the reminders; record this call. */
        const val EXTRA_REMINDERS = "open_reminders"
        const val EXTRA_RECORD = "record_call"
        private const val LOUD = "pawn-alerts"
        private const val SILENT = "pawn-alerts-silent"
        private const val ID = 4400
        private const val ACCENT = 0xFF3DE7FF.toInt()
        private val ICON_REMINDER = R.drawable.ic_popup_reminder
        private val ICON_CALL = R.drawable.ic_menu_my_calendar

        internal fun clock(at: Long): String = "%tR".format(at)
    }
}
