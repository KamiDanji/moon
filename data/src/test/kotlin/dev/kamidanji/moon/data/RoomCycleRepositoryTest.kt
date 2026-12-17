package dev.kamidanji.moon.data

import dev.kamidanji.moon.core.database.CycleDayEntity
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Period
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RoomCycleRepositoryTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun flow(vararg dates: String) = dates.map { CycleDayEntity(it, "medium", "", "", "") }
    private fun repo(rows: List<CycleDayEntity> = emptyList()) = RoomCycleRepository(FakeCycleDayDao(rows))
    private fun period(a: String, b: String) = Period(d(a), d(b))

    @Test fun anUnloggedDayIsNullButALoggedNoneDayIsNot() = runBlocking<Unit> {
        val r = repo(listOf(CycleDayEntity("2026-03-05", "none", "", "", "")))
        assertNull(r.observeDay(d("2026-03-04")).first())
        assertEquals(FlowIntensity.NONE, r.observeDay(d("2026-03-05")).first()?.flow)
    }

    @Test fun anUpsertedDayComesBackWithFlowTagsAndNote() = runBlocking<Unit> {
        val r = repo()
        val day = CycleDay(d("2026-03-05"), FlowIntensity.NONE, setOf(Symptom.HEADACHE), setOf(Mood.CALM), "no bleeding")
        r.upsert(day)
        assertEquals(day, r.observeDay(d("2026-03-05")).first())
    }

    @Test fun upsertReplacesAndDeleteReturnsToNotLogged() = runBlocking<Unit> {
        val r = repo()
        r.upsert(CycleDay(d("2026-03-05"), FlowIntensity.LIGHT))
        r.upsert(CycleDay(d("2026-03-05"), FlowIntensity.HEAVY, note = "v2"))
        assertEquals("v2", r.observeDay(d("2026-03-05")).first()?.note)
        r.delete(d("2026-03-05"))
        assertNull(r.observeDay(d("2026-03-05")).first())
    }

    @Test fun rangeIsInclusiveOnBothEndsAndExcludesNeighbours() = runBlocking<Unit> {
        val r = repo(flow("2026-02-28", "2026-03-01", "2026-03-15", "2026-03-31", "2026-04-01"))
        assertEquals(listOf(d("2026-03-01"), d("2026-03-15"), d("2026-03-31")), r.observeDays(d("2026-03-01")..d("2026-03-31")).first().map { it.date })
    }

    @Test fun aPeriodCrossingAMonthBoundaryKeepsItsTrueStartAndEndInBothMonths() = runBlocking<Unit> {
        val r = repo(flow("2026-01-30", "2026-01-31", "2026-02-01", "2026-02-02"))
        val expected = listOf(period("2026-01-30", "2026-02-02"))
        assertEquals(expected, r.observePeriods(d("2026-01-01")..d("2026-01-31")).first())
        assertEquals(expected, r.observePeriods(d("2026-02-01")..d("2026-02-28")).first())
        assertEquals(emptyList<Period>(), r.observePeriods(d("2026-03-01")..d("2026-03-31")).first())
    }

    @Test fun aPeriodCrossingAYearBoundaryIsOnePeriod() = runBlocking<Unit> {
        val r = repo(flow("2025-12-31", "2026-01-01"))
        assertEquals(listOf(period("2025-12-31", "2026-01-01")), r.observePeriods(d("2026-01-01")..d("2026-01-31")).first())
    }

    @Test fun mostRecentPeriodLooksAtTheWholeHistory() = runBlocking<Unit> {
        val r = repo(flow("2024-05-01", "2024-05-02", "2025-12-01", "2025-12-02"))
        assertEquals(period("2025-12-01", "2025-12-02"), r.observeMostRecentPeriod().first())
    }

    @Test fun noFlowDaysMeansNoMostRecentPeriod() = runBlocking<Unit> {
        val r = repo(listOf(CycleDayEntity("2026-03-05", "none", "cramps", "low", "bad day")))
        assertNull(r.observeMostRecentPeriod().first())
    }

    @Test fun noneDayBreaksAPeriodAcrossTheRepository() = runBlocking<Unit> {
        val r = repo(flow("2026-03-01", "2026-03-03") + CycleDayEntity("2026-03-02", "none", "", "", ""))
        assertEquals(listOf(period("2026-03-01", "2026-03-01"), period("2026-03-03", "2026-03-03")), r.observePeriods(d("2026-03-01")..d("2026-03-31")).first())
    }

    @Test fun loggingTheMissingDayMergesTwoPeriodsAndClearingItSplitsThemAgain() = runBlocking<Unit> {
        val r = repo(flow("2026-03-01", "2026-03-03"))
        r.upsert(CycleDay(d("2026-03-02"), FlowIntensity.LIGHT))
        assertEquals(period("2026-03-01", "2026-03-03"), r.observeMostRecentPeriod().first())
        r.delete(d("2026-03-02"))
        assertEquals(period("2026-03-03", "2026-03-03"), r.observeMostRecentPeriod().first())
    }

    @Test fun rowsThisVersionCannotReadDoNotBreakPeriodsOrQueries() = runBlocking<Unit> {
        val r = repo(flow("2026-03-01") + CycleDayEntity("2026-03-02", "from_the_future", "", "", ""))
        assertEquals(period("2026-03-01", "2026-03-01"), r.observeMostRecentPeriod().first())
        assertNotNull(r.observeDays(d("2026-03-01")..d("2026-03-31")).first().singleOrNull())
    }
    // ---------------------------------------------------------------- export / import support

    @Test fun allDaysReturnsEveryLoggedDayOldestFirstIncludingNoneDays() = runBlocking<Unit> {
        val r = repo(listOf(CycleDayEntity("2026-03-06", "light", "cramps", "", "b"), CycleDayEntity("2026-03-05", "none", "", "calm", "a")))
        assertEquals(listOf(d("2026-03-05"), d("2026-03-06")), r.allDays().map { it.date })
        assertEquals(FlowIntensity.NONE, r.allDays().first().flow)
    }

    @Test fun allDaysSkipsRowsThisVersionCannotReadWithoutFailing() = runBlocking<Unit> {
        val r = repo(listOf(CycleDayEntity("2026-03-05", "from-the-future", "", "", ""), CycleDayEntity("2026-03-06", "light", "", "", "")))
        assertEquals(listOf(d("2026-03-06")), r.allDays().map { it.date })
    }

    @Test fun replaceAllSwapsTheWholeHistoryForTheGivenDays() = runBlocking<Unit> {
        val r = repo(flow("2026-01-01", "2026-01-02"))
        val new = listOf(CycleDay(d("2026-05-05"), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS), setOf(Mood.LOW), "n"), CycleDay(d("2026-05-06"), FlowIntensity.NONE))
        r.replaceAll(new)
        assertEquals(new, r.allDays())
        assertNull(r.observeDay(d("2026-01-01")).first())
    }

    @Test fun replacingWithNothingEmptiesTheHistory() = runBlocking<Unit> {
        val r = repo(flow("2026-01-01"))
        r.replaceAll(emptyList())
        assertEquals(emptyList<CycleDay>(), r.allDays())
    }

    @Test fun aFailureWhileReplacingLeavesTheOldHistoryUntouched() = runBlocking<Unit> {
        val dao = FakeCycleDayDao(flow("2026-01-01", "2026-01-02"))
        val r = RoomCycleRepository(dao)
        dao.failOnReplace = true
        try { r.replaceAll(listOf(CycleDay(d("2026-05-05"), FlowIntensity.LIGHT))); org.junit.Assert.fail("must throw") } catch (_: IllegalStateException) { }
        assertEquals(listOf(d("2026-01-01"), d("2026-01-02")), r.allDays().map { it.date })
    }

    @Test fun twoEntriesForOneDateAreRefusedBeforeAnythingChanges() = runBlocking<Unit> {
        val r = repo(flow("2026-01-01"))
        val dup = listOf(CycleDay(d("2026-05-05"), FlowIntensity.LIGHT), CycleDay(d("2026-05-05"), FlowIntensity.HEAVY))
        try { r.replaceAll(dup); org.junit.Assert.fail("must throw") } catch (_: IllegalArgumentException) { }
        assertEquals(listOf(d("2026-01-01")), r.allDays().map { it.date })
    }

    @Test fun periodsAreRederivedFromTheReplacedHistory() = runBlocking<Unit> {
        val r = repo(flow("2026-01-01", "2026-01-02"))
        r.replaceAll(listOf("2026-06-01", "2026-06-02", "2026-06-03").map { CycleDay(d(it), FlowIntensity.MEDIUM) })
        assertEquals(period("2026-06-01", "2026-06-03"), r.observeMostRecentPeriod().first())
    }
}
