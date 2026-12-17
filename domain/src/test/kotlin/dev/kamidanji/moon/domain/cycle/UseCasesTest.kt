package dev.kamidanji.moon.domain.cycle

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UseCasesTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)
    private fun flowDays(vararg dates: String, flow: FlowIntensity = FlowIntensity.MEDIUM) = dates.map { CycleDay(d(it), flow) }

    // ---------------------------------------------------------------- LogDay / ClearDay

    @Test fun loggingAFlowDaySavesIt() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        assertEquals(LogDayResult.Saved, LogDay(repo, clock)(CycleDay(d("2026-03-15"), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS))))
        assertEquals(FlowIntensity.HEAVY, repo.observeDay(d("2026-03-15")).first()?.flow)
    }

    @Test fun aNoBleedingDayWithTagsAndANoteCanBeLogged() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        val day = CycleDay(d("2026-03-14"), FlowIntensity.NONE, setOf(Symptom.HEADACHE), setOf(Mood.ANXIOUS), "no bleeding today")
        assertEquals(LogDayResult.Saved, LogDay(repo, clock)(day))
        assertEquals(day, repo.observeDay(d("2026-03-14")).first())
        assertNull("a logged NONE day is not a period", repo.observeMostRecentPeriod().first())
    }

    @Test fun aBareNoneDayCanBeLogged() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        assertEquals(LogDayResult.Saved, LogDay(repo, clock)(CycleDay(d("2026-03-14"), FlowIntensity.NONE)))
        assertNotNull(repo.observeDay(d("2026-03-14")).first()) // logged...
        assertNull(repo.observeDay(d("2026-03-13")).first()) // ...unlike a day nobody logged
    }

    @Test fun anOverlongNoteIsRejectedAndNothingIsSaved() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        val result = LogDay(repo, clock)(CycleDay(d("2026-03-15"), FlowIntensity.NONE, note = "x".repeat(CycleDay.MAX_NOTE_LENGTH + 1)))
        assertEquals(LogDayResult.NoteTooLong, result)
        assertTrue(repo.upserts.isEmpty())
        assertEquals(LogDayResult.Saved, LogDay(repo, clock)(CycleDay(d("2026-03-15"), FlowIntensity.NONE, note = "x".repeat(CycleDay.MAX_NOTE_LENGTH))))
    }

    @Test fun futureDaysCannotBeLoggedButTodayCan() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        assertEquals(LogDayResult.DateInFuture, LogDay(repo, clock)(CycleDay(d("2026-03-16"), FlowIntensity.LIGHT)))
        assertTrue(repo.upserts.isEmpty())
        assertEquals(LogDayResult.Saved, LogDay(repo, clock)(CycleDay(d("2026-03-15"), FlowIntensity.LIGHT)))
    }

    @Test fun loggingADayAgainReplacesIt() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        val log = LogDay(repo, clock)
        log(CycleDay(d("2026-03-10"), FlowIntensity.LIGHT))
        log(CycleDay(d("2026-03-10"), FlowIntensity.HEAVY, note = "changed"))
        assertEquals(FlowIntensity.HEAVY, repo.observeDay(d("2026-03-10")).first()?.flow)
    }

    @Test fun clearingADayReturnsItToNotLogged() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-03-10"))
        ClearDay(repo)(d("2026-03-10"))
        assertNull(repo.observeDay(d("2026-03-10")).first())
    }

    @Test fun clearingTheMiddleDayOfAPeriodSplitsIt() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-03-10", "2026-03-11", "2026-03-12"))
        ClearDay(repo)(d("2026-03-11"))
        assertEquals(listOf(Period(d("2026-03-10"), d("2026-03-10")), Period(d("2026-03-12"), d("2026-03-12"))), repo.observePeriods(d("2026-03-01")..d("2026-03-31")).first())
    }

    // ---------------------------------------------------------------- calendar month

    @Test fun aMonthContainsOnlyItsOwnLoggedDays() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-02-28", "2026-03-01", "2026-03-31", "2026-04-01"))
        val month = ObserveCalendarMonth(repo)(YearMonth.of(2026, 3)).first()
        assertEquals(setOf(d("2026-03-01"), d("2026-03-31")), month.days.keys)
    }

    @Test fun aPeriodStartingInThePreviousMonthIsReportedWithItsTrueStartInTheNextMonth() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-01-30", "2026-01-31", "2026-02-01", "2026-02-02"))
        val feb = ObserveCalendarMonth(repo)(YearMonth.of(2026, 2)).first()
        assertEquals(listOf(Period(d("2026-01-30"), d("2026-02-02"))), feb.periods) // start is in January
        assertEquals(setOf(d("2026-02-01"), d("2026-02-02")), feb.days.keys) // but only February's days are in the grid data
        assertTrue(feb.isFlowDay(d("2026-02-02")))
        assertTrue(!feb.isFlowDay(d("2026-02-03")))
        val jan = ObserveCalendarMonth(repo)(YearMonth.of(2026, 1)).first()
        assertEquals(listOf(Period(d("2026-01-30"), d("2026-02-02"))), jan.periods) // and with its true end from January
    }

    @Test fun aMonthWithNoFlowHasNoPeriods() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-01-10"))
        assertEquals(emptyList<Period>(), ObserveCalendarMonth(repo)(YearMonth.of(2026, 3)).first().periods)
    }

    @Test fun theCalendarUpdatesWhenADayIsLogged() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository()
        val flow = ObserveCalendarMonth(repo)(YearMonth.of(2026, 3))
        assertTrue(flow.first().days.isEmpty())
        LogDay(repo, clock)(CycleDay(d("2026-03-05"), FlowIntensity.LIGHT))
        assertEquals(setOf(d("2026-03-05")), flow.first().days.keys)
    }

    // ---------------------------------------------------------------- home summary

    @Test fun homeFindsTheMostRecentPeriodEvenWhenItWasMonthsAgo() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2025-11-03", "2025-11-04", "2025-12-01", "2025-12-02", "2025-12-03"))
        val summary = ObserveHomeSummary(repo)(d("2026-03-15")).first()
        assertEquals(Period(d("2025-12-01"), d("2025-12-03")), summary.mostRecentPeriod)
        assertNull(summary.todayLog)
    }

    @Test fun homeDistinguishesLoggedNoneFromNotLoggedForToday() = runBlocking<Unit> {
        val notLogged = ObserveHomeSummary(InMemoryCycleRepository())(d("2026-03-15")).first()
        assertNull(notLogged.todayLog)
        assertNull(notLogged.mostRecentPeriod)
        val loggedNone = ObserveHomeSummary(InMemoryCycleRepository(listOf(CycleDay(d("2026-03-15"), FlowIntensity.NONE))))(d("2026-03-15")).first()
        assertEquals(FlowIntensity.NONE, loggedNone.todayLog?.flow)
        assertNull(loggedNone.mostRecentPeriod)
    }

    @Test fun homeSeesAPeriodThatCrossesIntoTodaysMonth() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-02-27", "2026-02-28", "2026-03-01", "2026-03-02"))
        assertEquals(Period(d("2026-02-27"), d("2026-03-02")), ObserveHomeSummary(repo)(d("2026-03-15")).first().mostRecentPeriod)
    }

    @Test fun aNoneDayAfterAPeriodDoesNotEraseIt() = runBlocking<Unit> {
        val repo = InMemoryCycleRepository(flowDays("2026-03-01", "2026-03-02") + CycleDay(d("2026-03-03"), FlowIntensity.NONE))
        assertEquals(Period(d("2026-03-01"), d("2026-03-02")), ObserveHomeSummary(repo)(d("2026-03-15")).first().mostRecentPeriod)
    }

    @Test fun theHomeSummaryCarriesAnEstimateOnlyWithEnoughCycles() = runBlocking {
        fun day(s: String) = CycleDay(d(s), FlowIntensity.MEDIUM)
        val two = InMemoryCycleRepository(listOf(day("2026-01-01"), day("2026-01-29")))
        assertNull(ObserveHomeSummary(two)(d("2026-03-15")).first().estimate)
        val three = InMemoryCycleRepository(listOf(day("2026-01-01"), day("2026-01-29"), day("2026-02-26")))
        val estimate = ObserveHomeSummary(three)(d("2026-03-15")).first().estimate
        assertEquals(d("2026-03-26"), estimate?.nextStart)
        assertEquals(2, estimate?.basedOnCycles)
    }
}
