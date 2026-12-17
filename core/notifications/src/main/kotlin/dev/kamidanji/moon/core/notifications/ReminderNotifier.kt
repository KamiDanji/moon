package dev.kamidanji.moon.core.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Posts the reminder notifications. */
interface ReminderNotifier {
    /** False if the user has not allowed notifications for Moon (or has blocked this channel). */
    fun canPost(): Boolean

    fun post(kind: ReminderKind)
}

/**
 * The notification says only that a reminder is due. It never mentions cycles, symptoms or dates, and it is
 * `VISIBILITY_SECRET`, so nothing about it shows on a locked screen. Tapping it opens Moon, which asks for the PIN.
 */
class AndroidReminderNotifier(private val context: Context) : ReminderNotifier {
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
        val channel = NotificationChannel(
            MoonNotificationChannels.REMINDERS,
            context.getString(R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.reminder_channel_description)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun canPost(): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(MoonNotificationChannels.REMINDERS)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun post(kind: ReminderKind) {
        ensureChannel()
        val text = when (kind) {
            ReminderKind.Daily -> R.string.reminder_daily_text
            ReminderKind.HeadsUp -> R.string.reminder_heads_up_text
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = open?.let { PendingIntent.getActivity(context, kind.requestCode, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val notification = Notification.Builder(context, MoonNotificationChannels.REMINDERS)
            .setSmallIcon(R.drawable.ic_notification_moon)
            .setContentTitle(context.getString(R.string.reminder_title))
            .setContentText(context.getString(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        manager.notify(kind.notificationId, notification)
    }
}
