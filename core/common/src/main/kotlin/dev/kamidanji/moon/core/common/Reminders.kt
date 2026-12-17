package dev.kamidanji.moon.core.common

import java.time.Instant
import java.time.LocalDate

/** What the user chose for reminders. Everything is off until they turn it on. */
data class ReminderPrefs(
    val dailyEnabled: Boolean = false,
    /** Minutes after local midnight, 0..1439. */
    val dailyMinuteOfDay: Int = DEFAULT_MINUTE_OF_DAY,
    val headsUpEnabled: Boolean = false,
    /** How many days before the estimated start the heads-up is sent. */
    val headsUpLeadDays: Int = DEFAULT_LEAD_DAYS,
) {
    init {
        require(dailyMinuteOfDay in 0..MAX_MINUTE_OF_DAY) { "minute of day out of range" }
        require(headsUpLeadDays in MIN_LEAD_DAYS..MAX_LEAD_DAYS) { "lead days out of range" }
    }

    val anyEnabled: Boolean get() = dailyEnabled || headsUpEnabled

    companion object {
        const val MAX_MINUTE_OF_DAY = 24 * 60 - 1
        const val DEFAULT_MINUTE_OF_DAY = 20 * 60
        const val MIN_LEAD_DAYS = 1
        const val MAX_LEAD_DAYS = 3
        const val DEFAULT_LEAD_DAYS = 2
    }
}

/**
 * What an alarm needs to know without opening the database (an alarm can fire while Moon is locked).
 * It holds dates derived from the user's data, so it is only ever stored encrypted.
 */
data class ReminderState(
    /** The date that was last known to be logged, so a reminder is not sent for a day already logged. */
    val loggedOn: LocalDate? = null,
    /** When the pending heads-up alarm should fire, or null if none is planned. */
    val headsUpAt: Instant? = null,
    /** The cycle (identified by its last logged start) that [headsUpAt] was planned for. */
    val headsUpCycle: LocalDate? = null,
    /** The estimated start the pending heads-up refers to. After this date the heads-up is dropped. */
    val headsUpStart: LocalDate? = null,
    /** The last cycle a heads-up was already sent for, so it is never sent twice. */
    val headsUpSentFor: LocalDate? = null,
)

data class ReminderRecord(val prefs: ReminderPrefs = ReminderPrefs(), val state: ReminderState = ReminderState())

/** The part of a cycle prediction the reminders need. */
data class ReminderPrediction(
    /** The last logged period start the estimate counts from. Identifies the cycle. */
    val cycleKey: LocalDate,
    /** The estimated start of the next period. */
    val expectedStart: LocalDate,
)
