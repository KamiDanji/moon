package dev.kamidanji.moon.core.notifications

import dev.kamidanji.moon.core.common.ReminderPrediction
import dev.kamidanji.moon.core.common.ReminderRecord
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** When the next alarms should fire. A null time means "no alarm of that kind". */
data class ReminderPlan(val daily: Instant?, val headsUp: Instant?)

/** A new record to store and the alarms to arm for it. */
data class Rescheduled(val record: ReminderRecord, val plan: ReminderPlan)

/**
 * Decides when reminders fire. Pure: it reads no clock and touches no storage, so every rule is unit-tested.
 *
 * Nothing here knows what the notification says; the wording is fixed and generic.
 */
class ReminderPlanner(private val zone: ZoneId) {

    /**
     * Used whenever the app can read its data: after the user changes a setting, logs or clears a day, or starts.
     *
     * @param loggedToday whether today (in [zone]) has a logged day right now.
     * @param prediction the current estimate, or null if there is not enough history.
     */
    fun reschedule(record: ReminderRecord, loggedToday: Boolean, prediction: ReminderPrediction?, now: Instant): Rescheduled {
        val today = today(now)
        val loggedOn = if (loggedToday) today else null
        val withLogged = record.copy(state = record.state.copy(loggedOn = loggedOn))
        val heads = headsUp(withLogged, prediction, now)
        val state = withLogged.state.copy(
            headsUpAt = heads?.at,
            headsUpCycle = heads?.let { prediction?.cycleKey },
            headsUpStart = heads?.let { prediction?.expectedStart },
        )
        val updated = withLogged.copy(state = state)
        return Rescheduled(updated, ReminderPlan(daily(updated, now), heads?.at))
    }

    /**
     * Used when the data cannot be read (after a reboot or an app update while Moon is locked): re-arm from what was
     * stored. A heads-up that was due while the phone was off fires a minute from now, unless its day has passed.
     */
    fun rearm(record: ReminderRecord, now: Instant): ReminderPlan {
        val s = record.state
        val pending = s.headsUpAt
        val heads = if (record.prefs.headsUpEnabled && pending != null && shouldPostHeadsUp(record, now)) maxOf(pending, now.plus(SOON)) else null
        return ReminderPlan(daily(record, now), heads)
    }

    /** True if the daily reminder should really be posted now (it may have been logged since the alarm was armed). */
    fun shouldPostDaily(record: ReminderRecord, now: Instant): Boolean =
        record.prefs.dailyEnabled && record.state.loggedOn != today(now)

    /** True if the pending heads-up should really be posted now. */
    fun shouldPostHeadsUp(record: ReminderRecord, now: Instant): Boolean {
        val s = record.state
        return record.prefs.headsUpEnabled && s.headsUpCycle != null && s.headsUpSentFor != s.headsUpCycle &&
            s.headsUpStart != null && today(now).isBefore(s.headsUpStart)
    }

    /** Marks the pending heads-up as sent, so it can never repeat for the same cycle. */
    fun afterHeadsUpSent(record: ReminderRecord): ReminderRecord {
        val s = record.state
        return record.copy(state = s.copy(headsUpSentFor = s.headsUpCycle ?: s.headsUpSentFor, headsUpAt = null, headsUpCycle = null, headsUpStart = null))
    }

    private class Heads(val at: Instant)

    private fun daily(record: ReminderRecord, now: Instant): Instant? {
        if (!record.prefs.dailyEnabled) return null
        val today = today(now)
        val time = LocalTime.of(record.prefs.dailyMinuteOfDay / 60, record.prefs.dailyMinuteOfDay % 60)
        val todayAt = at(today, time)
        val useToday = record.state.loggedOn != today && todayAt.isAfter(now)
        return if (useToday) todayAt else at(today.plusDays(1), time)
    }

    private fun headsUp(record: ReminderRecord, prediction: ReminderPrediction?, now: Instant): Heads? {
        val prefs = record.prefs
        if (!prefs.headsUpEnabled || prediction == null) return null
        if (record.state.headsUpSentFor == prediction.cycleKey) return null
        val today = today(now)
        if (!today.isBefore(prediction.expectedStart)) return null // the estimate is today or already past
        val target = at(prediction.expectedStart.minusDays(prefs.headsUpLeadDays.toLong()), HEADS_UP_TIME)
        return Heads(if (target.isAfter(now)) target else now.plus(SOON))
    }

    private fun today(now: Instant): LocalDate = now.atZone(zone).toLocalDate()

    /** A local date and time as an instant. A time that does not exist (spring forward) moves later, never earlier. */
    private fun at(date: LocalDate, time: LocalTime): Instant = ZonedDateTime.of(date, time, zone).toInstant()

    companion object {
        /** The heads-up is sent in the morning of its day. */
        val HEADS_UP_TIME: LocalTime = LocalTime.of(9, 0)

        /** Delay for something that is already due. */
        val SOON: Duration = Duration.ofMinutes(1)
    }
}
