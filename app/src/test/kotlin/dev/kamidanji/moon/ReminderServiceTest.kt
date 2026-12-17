package dev.kamidanji.moon

import dev.kamidanji.moon.core.common.ReminderPrediction
import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.notifications.ReminderAlarms
import dev.kamidanji.moon.core.notifications.ReminderKind
import dev.kamidanji.moon.core.notifications.ReminderNotifier
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import dev.kamidanji.moon.reminders.ReminderInputs
import dev.kamidanji.moon.reminders.ReminderRecordStore
import dev.kamidanji.moon.reminders.ReminderService
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderServiceTest {
    private class FakeStore(var record: ReminderRecord? = null) : ReminderRecordStore {
        var writes = 0
        var failWrites = false
        override fun read() = record
        override fun write(record: ReminderRecord) {
            if (failWrites) throw IOException("disk full")
            writes++; this.record = record
        }
    }

    private class FakeAlarms : ReminderAlarms {
        val armed = mutableMapOf<ReminderKind, Instant?>()
        val calls = mutableListOf<Pair<ReminderKind, Instant?>>()
        override fun arm(kind: ReminderKind, at: Instant?) { armed[kind] = at; calls += kind to at }
    }

    private class FakeNotifier(var allowed: Boolean = true) : ReminderNotifier {
        val posted = mutableListOf<ReminderKind>()
        override fun canPost() = allowed
        override fun post(kind: ReminderKind) { posted += kind }
    }

    private val zone = ZoneOffset.UTC
    private fun instant(date: String, time: String) = LocalDateTime.parse("${date}T$time:00").toInstant(ZoneOffset.UTC)
    private fun clockAt(date: String, time: String) = Clock.fixed(instant(date, time), zone)
    private fun d(s: String) = LocalDate.parse(s)

    private val store = FakeStore()
    private val alarms = FakeAlarms()
    private val notifier = FakeNotifier()
    private fun service(now: Clock) = ReminderService(store, alarms, notifier, now, { zone }, Dispatchers.Unconfined)

    private val daily = ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 20 * 60)
    private val both = ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 20 * 60, headsUpEnabled = true, headsUpLeadDays = 2)
    private val prediction = ReminderPrediction(d("2026-03-01"), d("2026-03-29"))
    private fun inputs(day: String, logged: Boolean = false, p: ReminderPrediction? = null) = ReminderInputs(d(day), logged, p)

    // ------------------------------------------------------------------ refresh

    @Test fun nothingConfiguredMeansNothingIsWrittenOrArmed() = runBlocking {
        service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-10"))
        assertEquals(0, store.writes); assertTrue(alarms.calls.isEmpty())
    }

    @Test fun refreshArmsTheDailyAlarmFromTheStoredPreferences() = runBlocking {
        store.record = ReminderRecord(daily)
        service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-10"))
        assertEquals(instant("2026-03-10", "20:00"), alarms.armed[ReminderKind.Daily])
        assertNull(alarms.armed[ReminderKind.HeadsUp])
    }

    @Test fun aLoggedTodayMovesTheDailyAlarmToTomorrowAndIsRemembered() = runBlocking {
        store.record = ReminderRecord(daily)
        service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-10", logged = true))
        assertEquals(instant("2026-03-11", "20:00"), alarms.armed[ReminderKind.Daily])
        assertEquals(d("2026-03-10"), store.record!!.state.loggedOn)
    }

    @Test fun aLogFromAnotherDayDoesNotCountAsToday() = runBlocking {
        store.record = ReminderRecord(daily)
        service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-09", logged = true)) // computed before midnight
        assertEquals(instant("2026-03-10", "20:00"), alarms.armed[ReminderKind.Daily])
    }

    @Test fun refreshPlansTheHeadsUpFromThePredictionAndStoresWhatAnAlarmNeeds() = runBlocking {
        store.record = ReminderRecord(both)
        service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-10", p = prediction))
        assertEquals(instant("2026-03-27", "09:00"), alarms.armed[ReminderKind.HeadsUp])
        assertEquals(d("2026-03-01"), store.record!!.state.headsUpCycle)
        assertEquals(d("2026-03-29"), store.record!!.state.headsUpStart)
    }

    @Test fun anUnchangedRefreshDoesNotRewriteTheFile() = runBlocking {
        store.record = ReminderRecord(both)
        val s = service(clockAt("2026-03-10", "10:00"))
        s.refresh(inputs("2026-03-10", p = prediction))
        val writes = store.writes
        s.refresh(inputs("2026-03-10", p = prediction))
        assertEquals(writes, store.writes)
    }

    @Test fun aFailedSaveStillArmsTheAlarmsForNow() = runBlocking {
        store.record = ReminderRecord(daily); store.failWrites = true
        service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-10", logged = true))
        assertEquals(instant("2026-03-11", "20:00"), alarms.armed[ReminderKind.Daily])
    }

    // ------------------------------------------------------------------ settings changes

    @Test fun turningTheDailyReminderOnArmsItAndOffCancelsIt() = runBlocking {
        val s = service(clockAt("2026-03-10", "10:00"))
        s.refresh(inputs("2026-03-10")) // data seen while unlocked, nothing configured yet
        assertEquals(daily, s.updatePrefs { daily })
        assertEquals(instant("2026-03-10", "20:00"), alarms.armed[ReminderKind.Daily])
        assertEquals(daily, store.record!!.prefs)
        s.updatePrefs { it.copy(dailyEnabled = false) }
        assertNull(alarms.armed[ReminderKind.Daily])
        assertEquals(ReminderPrefs(dailyEnabled = false, dailyMinuteOfDay = 20 * 60), s.prefs())
    }

    @Test fun changingTheTimeMovesTheAlarm() = runBlocking {
        val s = service(clockAt("2026-03-10", "10:00"))
        s.refresh(inputs("2026-03-10"))
        s.updatePrefs { daily }
        s.updatePrefs { it.copy(dailyMinuteOfDay = 22 * 60 + 15) }
        assertEquals(instant("2026-03-10", "22:15"), alarms.armed[ReminderKind.Daily])
    }

    @Test fun turningTheHeadsUpOnUsesThePredictionAlreadySeen() = runBlocking {
        val s = service(clockAt("2026-03-10", "10:00"))
        s.refresh(inputs("2026-03-10", p = prediction))
        s.updatePrefs { both }
        assertEquals(instant("2026-03-27", "09:00"), alarms.armed[ReminderKind.HeadsUp])
    }

    @Test fun changingASettingBeforeAnyDataWasSeenSavesItAndArmsTheDailyOnly() = runBlocking {
        val s = service(clockAt("2026-03-10", "10:00"))
        s.updatePrefs { both }
        assertEquals(both, store.record!!.prefs)
        assertEquals(instant("2026-03-10", "20:00"), alarms.armed[ReminderKind.Daily])
        assertNull(alarms.armed[ReminderKind.HeadsUp])
    }

    @Test fun prefsReadAsAllOffWhenNothingWasSaved() = runBlocking { assertEquals(ReminderPrefs(), service(clockAt("2026-03-10", "10:00")).prefs()) }

    // ------------------------------------------------------------------ alarms going off

    @Test fun theDailyAlarmPostsOnceAndArmsTomorrow() = runBlocking {
        store.record = ReminderRecord(daily)
        service(clockAt("2026-03-10", "20:01")).onAlarm(ReminderKind.Daily)
        assertEquals(listOf(ReminderKind.Daily), notifier.posted)
        assertEquals(instant("2026-03-11", "20:00"), alarms.armed[ReminderKind.Daily])
    }

    @Test fun theDailyAlarmStaysQuietIfTodayWasLoggedButStillArmsTomorrow() = runBlocking {
        store.record = ReminderRecord(daily).let { it.copy(state = it.state.copy(loggedOn = d("2026-03-10"))) }
        service(clockAt("2026-03-10", "20:01")).onAlarm(ReminderKind.Daily)
        assertTrue(notifier.posted.isEmpty())
        assertEquals(instant("2026-03-11", "20:00"), alarms.armed[ReminderKind.Daily])
    }

    @Test fun theDailyAlarmStaysQuietIfNotificationsAreNotAllowedButKeepsGoing() = runBlocking {
        notifier.allowed = false; store.record = ReminderRecord(daily)
        service(clockAt("2026-03-10", "20:01")).onAlarm(ReminderKind.Daily)
        assertTrue(notifier.posted.isEmpty())
        assertEquals(instant("2026-03-11", "20:00"), alarms.armed[ReminderKind.Daily])
    }

    @Test fun anAlarmWithNoRecordDoesNothingAtAll() = runBlocking {
        service(clockAt("2026-03-10", "20:01")).onAlarm(ReminderKind.Daily)
        service(clockAt("2026-03-10", "20:01")).onAlarm(ReminderKind.HeadsUp)
        assertTrue(notifier.posted.isEmpty()); assertTrue(alarms.calls.isEmpty())
    }

    @Test fun aDailyAlarmAfterTheReminderWasTurnedOffPostsNothingAndArmsNothing() = runBlocking {
        store.record = ReminderRecord(ReminderPrefs())
        service(clockAt("2026-03-10", "20:01")).onAlarm(ReminderKind.Daily)
        assertTrue(notifier.posted.isEmpty()); assertNull(alarms.armed[ReminderKind.Daily])
    }

    private fun plannedHeadsUp(): ReminderRecord {
        store.record = ReminderRecord(both)
        runBlocking { service(clockAt("2026-03-10", "10:00")).refresh(inputs("2026-03-10", p = prediction)) }
        alarms.calls.clear()
        return store.record!!
    }

    @Test fun theHeadsUpAlarmPostsOnceMarksItSentAndDoesNotRepeat() = runBlocking {
        plannedHeadsUp()
        val s = service(clockAt("2026-03-27", "09:02"))
        s.onAlarm(ReminderKind.HeadsUp)
        assertEquals(listOf(ReminderKind.HeadsUp), notifier.posted)
        assertEquals(d("2026-03-01"), store.record!!.state.headsUpSentFor)
        assertNull(alarms.armed[ReminderKind.HeadsUp])
        s.onAlarm(ReminderKind.HeadsUp) // a duplicate delivery
        assertEquals(1, notifier.posted.size)
        s.refresh(inputs("2026-03-27", p = prediction)) // the data is read again: still not planned twice
        assertNull(alarms.armed[ReminderKind.HeadsUp])
    }

    @Test fun ifNotificationsAreNotAllowedTheHeadsUpIsNotMarkedSent() = runBlocking {
        plannedHeadsUp(); notifier.allowed = false
        service(clockAt("2026-03-27", "09:02")).onAlarm(ReminderKind.HeadsUp)
        assertTrue(notifier.posted.isEmpty())
        assertNull(store.record!!.state.headsUpSentFor)
        notifier.allowed = true // allowed later in the same cycle: the next refresh plans it again, right away
        service(clockAt("2026-03-27", "18:00")).refresh(inputs("2026-03-27", p = prediction))
        assertEquals(instant("2026-03-27", "18:01"), alarms.armed[ReminderKind.HeadsUp])
    }

    @Test fun aHeadsUpTurnedOffMeanwhileIsNotPosted() = runBlocking {
        val rec = plannedHeadsUp()
        store.record = rec.copy(prefs = rec.prefs.copy(headsUpEnabled = false))
        service(clockAt("2026-03-27", "09:02")).onAlarm(ReminderKind.HeadsUp)
        assertTrue(notifier.posted.isEmpty())
    }

    // ------------------------------------------------------------------ re-arm after reboot, update, clock change

    @Test fun rearmRestoresBothAlarmsFromTheStoredRecordWithoutTheDatabase() = runBlocking {
        plannedHeadsUp(); alarms.armed.clear()
        service(clockAt("2026-03-15", "08:00")).rearm()
        assertEquals(instant("2026-03-15", "20:00"), alarms.armed[ReminderKind.Daily])
        assertEquals(instant("2026-03-27", "09:00"), alarms.armed[ReminderKind.HeadsUp])
    }

    @Test fun rearmWithNoRecordDoesNothing() = runBlocking {
        service(clockAt("2026-03-15", "08:00")).rearm()
        assertTrue(alarms.calls.isEmpty())
    }

    @Test fun rearmRespectsTheTimeZoneInForceNow() = runBlocking {
        store.record = ReminderRecord(daily)
        val tokyo = ZoneId.of("Asia/Tokyo")
        val s = ReminderService(store, alarms, notifier, Clock.fixed(instant("2026-03-10", "12:00"), tokyo), { tokyo }, Dispatchers.Unconfined)
        s.rearm() // 12:00 UTC is 21:00 in Tokyo, so today's 20:00 has passed
        assertEquals(LocalDateTime.parse("2026-03-11T20:00:00").atZone(tokyo).toInstant(), alarms.armed[ReminderKind.Daily])
    }

    // ------------------------------------------------------------------ reading inputs from the data

    private fun day(date: String, flow: FlowIntensity = FlowIntensity.MEDIUM) = CycleDay(d(date), flow)

    @Test fun inputsReportTodayAndTheEstimateFromLoggedPeriods() {
        val days = listOf("2026-01-01", "2026-01-29", "2026-02-26").flatMap { listOf(day(it), day(d(it).plusDays(1).toString())) } + day("2026-03-10", FlowIntensity.NONE)
        val i = service(clockAt("2026-03-10", "10:00")).inputsFor(days)
        assertEquals(d("2026-03-10"), i.date)
        assertTrue("a NONE day is still a logged day", i.loggedOnDate)
        assertEquals(ReminderPrediction(d("2026-02-26"), d("2026-03-26")), i.prediction)
    }

    @Test fun inputsWithTooLittleHistoryHaveNoEstimateAndNotLoggedToday() {
        val i = service(clockAt("2026-03-10", "10:00")).inputsFor(listOf(day("2026-03-01")))
        assertNull(i.prediction); assertFalse(i.loggedOnDate)
    }

    // ------------------------------------------------------------------ following the data

    @Test fun watchingReplansWhenADayIsLoggedAndStopsWhenCancelled() = runBlocking {
        store.record = ReminderRecord(daily)
        val repo = InMemoryCycleRepository()
        val s = service(clockAt("2026-03-10", "10:00"))
        val job = async { s.watch(repo) }
        withTimeout(5_000) { while (alarms.armed[ReminderKind.Daily] != instant("2026-03-10", "20:00")) delay(10) }
        repo.upsert(day("2026-03-10"))
        withTimeout(5_000) { while (alarms.armed[ReminderKind.Daily] != instant("2026-03-11", "20:00")) delay(10) }
        repo.delete(d("2026-03-10"))
        withTimeout(5_000) { while (alarms.armed[ReminderKind.Daily] != instant("2026-03-10", "20:00")) delay(10) }
        job.cancel()
        val calls = alarms.calls.size
        repo.upsert(day("2026-03-10"))
        delay(200)
        assertEquals("nothing changes after the watcher is cancelled (the app locked)", calls, alarms.calls.size)
    }
}
