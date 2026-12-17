package dev.kamidanji.moon.core.common

/**
 * The reminder settings the Settings screen may use. It is implemented in the app module, so a feature never sees
 * alarms, notifications or the encrypted record. Turning a reminder on needs the notification permission, which the
 * screen asks for before it calls [update].
 */
interface ReminderSettings {
    /** The saved choices, or everything off if nothing was ever saved. */
    suspend fun load(): ReminderPrefs

    /** Applies [change], saves it and re-plans the alarms. Returns what was saved. */
    suspend fun update(change: (ReminderPrefs) -> ReminderPrefs): ReminderPrefs
}
