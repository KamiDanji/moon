package dev.kamidanji.moon.core.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant

/** Arms and cancels the reminder alarms. */
interface ReminderAlarms {
    /** Arms [kind] for [at], replacing any earlier alarm of that kind. A null [at] cancels it. */
    fun arm(kind: ReminderKind, at: Instant?)
}

/**
 * Inexact alarms: Android may deliver them a little late to save battery, and no exact-alarm permission is needed.
 * They still fire while the phone is dozing (`setAndAllowWhileIdle`). The alarm only wakes [receiver], which is
 * not exported; it carries no data.
 */
class AndroidReminderAlarms(private val context: Context, private val receiver: Class<*>) : ReminderAlarms {
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)

    override fun arm(kind: ReminderKind, at: Instant?) {
        val pending = pendingIntent(kind)
        if (at == null) {
            alarmManager.cancel(pending)
            pending.cancel()
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending)
        }
    }

    private fun pendingIntent(kind: ReminderKind): PendingIntent {
        val intent = Intent(context, receiver).setAction(kind.action)
        return PendingIntent.getBroadcast(context, kind.requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
