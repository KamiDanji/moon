package dev.kamidanji.moon.core.notifications

/** The two reminders. Each has its own alarm, so one can be changed without touching the other. */
enum class ReminderKind(val action: String, val requestCode: Int, val notificationId: Int) {
    Daily("dev.kamidanji.moon.action.REMINDER_DAILY", 7101, 7101),
    HeadsUp("dev.kamidanji.moon.action.REMINDER_HEADS_UP", 7102, 7102);

    companion object {
        fun fromAction(action: String?): ReminderKind? = entries.firstOrNull { it.action == action }
    }
}
