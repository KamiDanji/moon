package dev.kamidanji.moon.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.kamidanji.moon.MoonApplication
import dev.kamidanji.moon.core.notifications.ReminderKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Wakes for the reminder alarms and for the broadcasts after which alarms must be armed again (reboot, app update,
 * clock or time zone change). Not exported: alarms reach it through Moon's own PendingIntents, and the system
 * broadcasts are delivered to it by the platform. It never opens the database and carries no data.
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val service = (context.applicationContext as? MoonApplication)?.container?.reminders ?: return
        val kind = ReminderKind.fromAction(action)
        val rearm = action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_TIME_CHANGED
        if (kind == null && !rearm) return
        val pending = goAsync()
        scope.launch {
            try {
                withTimeout(TIMEOUT_MS) { if (kind != null) service.onAlarm(kind) else service.rearm() }
            } catch (_: Exception) {
                // A failed or timed-out run is retried by the next alarm, boot or unlock; nothing sensitive to report.
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 8_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
