package dev.kamidanji.moon.core.notifications

import dev.kamidanji.moon.core.common.ReminderPrediction
import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.common.ReminderState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPlannerTest {
    private val utc = ZoneId.of("UTC")
    private val planner = ReminderPlanner(utc)
    private fun at(date: String, time: String, zone: ZoneId = utc): Instant = java.time.LocalDateTime.parse("${date}T$time:00").atZone(zone).toInstant()
    private fun d(s: String) = LocalDate.parse(s)
    private val daily20 = ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 20 * 60)
    private val prediction = ReminderPrediction(cycleKey = d("2026-03-01"), expectedStart = d("2026-03-29"))

    private fun record(prefs: ReminderPrefs = ReminderPrefs(), state: ReminderState = ReminderState()) = ReminderRecord(prefs, state)
    private fun plan(rec: ReminderRecord, now: Instant, logged: Boolean = false, p: ReminderPrediction? = null) = planner.reschedule(rec, logged, p, now)

    // ------------------------------------------------------------------ daily

    @Test fun nothingIsPlannedWhileEverythingIsOff() {
        val r = plan(record(), at("2026-03-10", "10:00"), p = prediction)
        assertNull(r.plan.daily); assertNull(r.plan.headsUp)
    }

    @Test fun dailyFiresTodayIfTheTimeIsStillAhead() =
        assertEquals(at("2026-03-10", "20:00"), plan(record(daily20), at("2026-03-10", "10:00")).plan.daily)

    @Test fun dailyFiresTomorrowIfTheTimeHasPassed() =
        assertEquals(at("2026-03-11", "20:00"), plan(record(daily20), at("2026-03-10", "21:00")).plan.daily)

    @Test fun dailyAtExactlyTheTimeMovesToTomorrow() =
        assertEquals(at("2026-03-11", "20:00"), plan(record(daily20), at("2026-03-10", "20:00")).plan.daily)

    @Test fun dailySkipsTodayWhenTodayIsAlreadyLogged() =
        assertEquals(at("2026-03-11", "20:00"), plan(record(daily20), at("2026-03-10", "10:00"), logged = true).plan.daily)

    @Test fun anEarlierLogDoesNotSuppressToday() {
        val rec = record(daily20, ReminderState(loggedOn = d("2026-03-09")))
        assertEquals(at("2026-03-10", "20:00"), plan(rec, at("2026-03-10", "10:00"), logged = false).plan.daily)
    }

    @Test fun midnightAndLastMinuteTimesWork() {
        assertEquals(at("2026-03-11", "00:00"), plan(record(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 0)), at("2026-03-10", "00:00")).plan.daily)
        assertEquals(at("2026-03-10", "23:59"), plan(record(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 1439)), at("2026-03-10", "10:00")).plan.daily)
    }

    @Test fun rescheduleRecordsWhetherTodayIsLogged() {
        val now = at("2026-03-10", "10:00")
        assertEquals(d("2026-03-10"), plan(record(daily20), now, logged = true).record.state.loggedOn)
        val cleared = plan(record(daily20, ReminderState(loggedOn = d("2026-03-10"))), now, logged = false)
        assertNull(cleared.record.state.loggedOn)
        assertEquals(at("2026-03-10", "20:00"), cleared.plan.daily)
    }

    @Test fun theDayIsTheUsersLocalDayNotUtc() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val p = ReminderPlanner(tokyo)
        val now = at("2026-03-10", "23:30", ZoneId.of("UTC")) // already March 11 in Tokyo, 08:30
        val r = p.reschedule(record(daily20), false, null, now)
        assertEquals(at("2026-03-11", "20:00", tokyo), r.plan.daily)
    }

    @Test fun theLocalDayDecidesEvenWhenUtcIsAlreadyTomorrow() {
        val ny = ZoneId.of("America/New_York")
        val rec = record(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 23 * 60))
        val now = Instant.parse("2026-03-11T02:00:00Z") // 22:00 on March 10 in New York, but already March 11 in UTC
        assertEquals(at("2026-03-10", "23:00", ny), ReminderPlanner(ny).reschedule(rec, false, null, now).plan.daily)
    }

    @Test fun theLocalDayDecidesWhetherALogCountsAsToday() {
        val ny = ZoneId.of("America/New_York")
        val rec = record(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 23 * 60))
        val now = Instant.parse("2026-03-11T02:00:00Z")
        val r = ReminderPlanner(ny).reschedule(rec, true, null, now)
        assertEquals(d("2026-03-10"), r.record.state.loggedOn)
        assertEquals(at("2026-03-11", "23:00", ny), r.plan.daily)
    }

    @Test fun aDueHeadsUpWaitsExactlyOneMinute() {
        val now = at("2026-03-27", "15:00")
        assertEquals(60L, java.time.Duration.between(now, plan(record(heads2), now, p = prediction).plan.headsUp).seconds)
    }

    @Test fun aTimeThatDoesNotExistOnSpringForwardMovesLater() {
        val ny = ZoneId.of("America/New_York")
        val p = ReminderPlanner(ny)
        val rec = record(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 2 * 60 + 30))
        val r = p.reschedule(rec, false, null, at("2026-03-08", "00:30", ny))
        assertEquals(ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, ny).toInstant(), r.plan.daily)
    }

    @Test fun anAmbiguousTimeOnFallBackFiresOnceAtTheFirstOccurrence() {
        val ny = ZoneId.of("America/New_York")
        val p = ReminderPlanner(ny)
        val rec = record(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 60 + 30)) // 01:30 happens twice on 2026-11-01
        val r = p.reschedule(rec, false, null, at("2026-11-01", "00:10", ny))
        assertEquals(ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, ny).withEarlierOffsetAtOverlap().toInstant(), r.plan.daily)
    }

    @Test fun theDayAfterFallBackIsStillOneDayLater() {
        val ny = ZoneId.of("America/New_York")
        val p = ReminderPlanner(ny)
        val r = p.reschedule(record(daily20), false, null, at("2026-11-01", "21:00", ny))
        assertEquals(at("2026-11-02", "20:00", ny), r.plan.daily)
    }

    // ------------------------------------------------------------------ heads-up

    private val heads2 = ReminderPrefs(headsUpEnabled = true, headsUpLeadDays = 2)

    @Test fun headsUpFiresInTheMorningTheChosenNumberOfDaysBefore() {
        val r = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction)
        assertEquals(at("2026-03-27", "09:00"), r.plan.headsUp)
        assertEquals(at("2026-03-27", "09:00"), r.record.state.headsUpAt)
        assertEquals(prediction.cycleKey, r.record.state.headsUpCycle)
        assertEquals(prediction.expectedStart, r.record.state.headsUpStart)
    }

    @Test fun leadDaysMoveTheDate() {
        for (lead in 1..3) {
            val r = plan(record(ReminderPrefs(headsUpEnabled = true, headsUpLeadDays = lead)), at("2026-03-10", "12:00"), p = prediction)
            assertEquals(at("2026-03-29", "09:00").minusSeconds(lead * 86_400L), r.plan.headsUp)
        }
    }

    @Test fun noPredictionNoHeadsUpAndNoLeftoverState() {
        val old = ReminderState(headsUpAt = at("2026-03-27", "09:00"), headsUpCycle = d("2026-03-01"), headsUpStart = d("2026-03-29"))
        val r = plan(record(heads2, old), at("2026-03-10", "12:00"), p = null)
        assertNull(r.plan.headsUp); assertNull(r.record.state.headsUpAt); assertNull(r.record.state.headsUpCycle); assertNull(r.record.state.headsUpStart)
    }

    @Test fun turningHeadsUpOffClearsThePendingOne() {
        val first = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction)
        val off = plan(first.record.copy(prefs = ReminderPrefs()), at("2026-03-10", "12:05"), p = prediction)
        assertNull(off.plan.headsUp); assertNull(off.record.state.headsUpAt)
    }

    @Test fun ifTheMorningHasPassedButTheStartIsStillAheadItFiresInAMinute() {
        val now = at("2026-03-27", "15:00")
        assertEquals(now.plus(ReminderPlanner.SOON), plan(record(heads2), now, p = prediction).plan.headsUp)
    }

    @Test fun turningItOnInsideTheLeadWindowFiresInAMinute() {
        val now = at("2026-03-28", "10:00") // one day before the estimate, lead is two
        assertEquals(now.plus(ReminderPlanner.SOON), plan(record(heads2), now, p = prediction).plan.headsUp)
    }

    @Test fun noHeadsUpOnTheEstimatedDayOrAfter() {
        assertNull(plan(record(heads2), at("2026-03-29", "00:01"), p = prediction).plan.headsUp)
        assertNull(plan(record(heads2), at("2026-04-05", "10:00"), p = prediction).plan.headsUp)
    }

    @Test fun aHeadsUpAlreadySentForThisCycleIsNotPlannedAgain() {
        val sent = ReminderState(headsUpSentFor = prediction.cycleKey)
        assertNull(plan(record(heads2, sent), at("2026-03-10", "12:00"), p = prediction).plan.headsUp)
    }

    @Test fun aNewCycleGetsANewHeadsUpEvenAfterAnEarlierOneWasSent() {
        val sent = ReminderState(headsUpSentFor = d("2026-02-01"))
        assertEquals(at("2026-03-27", "09:00"), plan(record(heads2, sent), at("2026-03-10", "12:00"), p = prediction).plan.headsUp)
    }

    @Test fun afterSendingTheRecordRemembersAndClearsThePending() {
        val planned = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction).record
        val after = planner.afterHeadsUpSent(planned)
        assertEquals(prediction.cycleKey, after.state.headsUpSentFor)
        assertNull(after.state.headsUpAt); assertNull(after.state.headsUpCycle); assertNull(after.state.headsUpStart)
        assertNull(plan(after, at("2026-03-12", "12:00"), p = prediction).plan.headsUp)
    }

    @Test fun afterSendingWithNothingPendingKeepsTheOldSentMarker() {
        val rec = record(heads2, ReminderState(headsUpSentFor = d("2026-02-01")))
        assertEquals(d("2026-02-01"), planner.afterHeadsUpSent(rec).state.headsUpSentFor)
    }

    // ------------------------------------------------------------------ re-arming without data (reboot, update)

    @Test fun rearmKeepsTheDailyAndAFutureHeadsUp() {
        val planned = plan(record(ReminderPrefs(dailyEnabled = true, headsUpEnabled = true, headsUpLeadDays = 2), ReminderState()), at("2026-03-10", "12:00"), p = prediction).record
        val r = planner.rearm(planned, at("2026-03-15", "08:00"))
        assertEquals(at("2026-03-15", "20:00"), r.daily)
        assertEquals(at("2026-03-27", "09:00"), r.headsUp)
    }

    @Test fun rearmFiresAMissedHeadsUpInAMinuteIfTheStartIsStillAhead() {
        val planned = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction).record
        val now = at("2026-03-28", "07:00") // phone was off through the morning of the 27th
        assertEquals(now.plus(ReminderPlanner.SOON), planner.rearm(planned, now).headsUp)
    }

    @Test fun rearmDropsAMissedHeadsUpOnceTheEstimatedDayHasCome() {
        val planned = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction).record
        assertNull(planner.rearm(planned, at("2026-03-29", "08:00")).headsUp)
    }

    @Test fun rearmDoesNotResendAHeadsUpThatWasSent() {
        val planned = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction).record
        assertNull(planner.rearm(planner.afterHeadsUpSent(planned), at("2026-03-15", "08:00")).headsUp)
    }

    @Test fun rearmRespectsAHeadsUpThatWasTurnedOff() {
        val planned = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction).record
        assertNull(planner.rearm(planned.copy(prefs = ReminderPrefs()), at("2026-03-15", "08:00")).headsUp)
    }

    @Test fun rearmSkipsTodayWhenItWasLoggedToday() {
        val rec = record(daily20, ReminderState(loggedOn = d("2026-03-10")))
        assertEquals(at("2026-03-11", "20:00"), planner.rearm(rec, at("2026-03-10", "12:00")).daily)
    }

    @Test fun rearmWithEverythingOffPlansNothing() {
        val r = planner.rearm(record(), at("2026-03-10", "12:00"))
        assertNull(r.daily); assertNull(r.headsUp)
    }

    // ------------------------------------------------------------------ re-checking when an alarm fires

    @Test fun dailyIsPostedUnlessTodayWasLoggedOrItIsOff() {
        val now = at("2026-03-10", "20:00")
        assertTrue(planner.shouldPostDaily(record(daily20), now))
        assertFalse(planner.shouldPostDaily(record(daily20, ReminderState(loggedOn = d("2026-03-10"))), now))
        assertTrue(planner.shouldPostDaily(record(daily20, ReminderState(loggedOn = d("2026-03-09"))), now))
        assertFalse(planner.shouldPostDaily(record(ReminderPrefs()), now))
    }

    @Test fun headsUpIsPostedOnlyWhilePendingEnabledNotSentAndBeforeTheStart() {
        val planned = plan(record(heads2), at("2026-03-10", "12:00"), p = prediction).record
        val now = at("2026-03-27", "09:00")
        assertTrue(planner.shouldPostHeadsUp(planned, now))
        assertFalse("off", planner.shouldPostHeadsUp(planned.copy(prefs = ReminderPrefs()), now))
        assertFalse("already sent", planner.shouldPostHeadsUp(planner.afterHeadsUpSent(planned), now))
        assertFalse("nothing pending", planner.shouldPostHeadsUp(record(heads2), now))
        assertFalse("start day reached", planner.shouldPostHeadsUp(planned, at("2026-03-29", "09:00")))
    }
}
