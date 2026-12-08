package com.example.speechnotes.entities

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.example.speechnotes.MainActivity
import com.example.speechnotes.R

/** One scheduled local reminder; fired by [ReminderReceiver] as a standard notification. */
data class ScheduledReminder(
    val id: Long,
    val timeMillis: Long,
    val label: String,
    val noteId: Long?,
)

/**
 * Local reminders without any server or calendar write access. Exact delivery via
 * `setAlarmClock` only where the system permits it; otherwise an inexact
 * `setAndAllowWhileIdle` alarm, which needs no permission and still fires within a few
 * minutes of the target even in Doze. The fired notification uses only the standard system
 * template. Alarms do not survive a reboot; that is the accepted trade-off for staying
 * permission-free.
 */
class ReminderStore(private val context: Context) {

    /** True when the exact alarm got scheduled; false means the inexact fallback was used. */
    fun schedule(timeMillis: Long, label: String, noteId: Long?): Boolean {
        val id = timeMillis.coerceAtLeast(0L) / 1000L * 1000L + (label.hashCode() and 0xFFF)
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val openIntent = PendingIntent.getBroadcast(
            context,
            (id % Int.MAX_VALUE).toInt(),
            Intent(context, ReminderReceiver::class.java)
                .putExtra(ReminderReceiver.EXTRA_ID, id)
                .putExtra(ReminderReceiver.EXTRA_TIME, timeMillis)
                .putExtra(ReminderReceiver.EXTRA_LABEL, label)
                .putExtra(ReminderReceiver.EXTRA_NOTE_ID, noteId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // SCHEDULE_EXACT_ALARM is denied by default for apps targeting 33+, so exact delivery is
        // a best effort; the inexact alarm keeps reminders working everywhere without permissions.
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        return runCatching {
            if (exactAllowed) {
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(timeMillis, openIntent), openIntent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + (timeMillis - System.currentTimeMillis()).coerceAtLeast(0L), openIntent)
            }
        }.recoverCatching {
            // A stubborn SecurityException must never reach the user as a crash.
            manager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + (timeMillis - System.currentTimeMillis()).coerceAtLeast(0L),
                openIntent,
            )
        }.isSuccess
    }

    fun cancel(id: Long) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(
            context,
            (id % Int.MAX_VALUE).toInt(),
            Intent(context, ReminderReceiver::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (intent != null) manager.cancel(intent)
    }

    companion object {
        const val CHANNEL_ID = "reminders"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.reminder_channel), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = context.getString(R.string.reminder_channel_desc) },
            )
        }

        /** Builds the fired reminder notification; kept next to the receiver for the single template rule. */
        fun notification(context: Context, reminder: ScheduledReminder): Notification {
            ensureChannel(context)
            val content = PendingIntent.getActivity(
                context,
                (reminder.id % Int.MAX_VALUE).toInt(),
                Intent(context, MainActivity::class.java)
                    .setAction(ReminderReceiver.ACTION_OPEN_REMINDER)
                    .putExtra(ReminderReceiver.EXTRA_NOTE_ID, reminder.noteId)
                    .putExtra(ReminderReceiver.EXTRA_ID, reminder.id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            return builder
                .setSmallIcon(R.drawable.ic_notifications_24)
                .setContentTitle(context.getString(R.string.reminder_title))
                .setContentText(reminder.label)
                .setStyle(Notification.BigTextStyle().bigText(reminder.label))
                .setContentIntent(content)
                .setAutoCancel(true)
                .build()
        }
    }
}

/** Fires the scheduled reminder as a plain system notification; no custom UI. */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, 0L)
        val label = intent.getStringExtra(EXTRA_LABEL).orEmpty().ifBlank { context.getString(R.string.reminder_title) }
        val reminder = ScheduledReminder(
            id = id,
            timeMillis = intent.getLongExtra(EXTRA_TIME, 0L),
            label = label,
            noteId = intent.getLongExtra(EXTRA_NOTE_ID, -1L).takeIf { it >= 0 },
        )
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(reminder.id.toInt(), ReminderStore.notification(context, reminder))
    }

    companion object {
        const val EXTRA_ID = "reminder_id"
        const val EXTRA_TIME = "reminder_time"
        const val EXTRA_LABEL = "reminder_label"
        const val EXTRA_NOTE_ID = "reminder_note_id"
        const val ACTION_OPEN_REMINDER = "com.example.speechnotes.OPEN_REMINDER"
    }
}
