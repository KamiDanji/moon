package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PeriodGroupingTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun day(date: String, flow: FlowIntensity, symptoms: Set<Symptom> = emptySet(), note: String = "") =
        CycleDay(d(date), flow, symptoms, note = note)
    private fun run(vararg days: CycleDay) = ConsecutiveFlowDays.derive(days.toList())
    private fun period(start: String, end: String) = Period(d(start), d(end))

    @Test fun noDaysMeansNoPeriods() = assertEquals(emptyList<Period>(), run())

    @Test fun aSingleFlowDayIsAOneDayPeriod() {
        val p = run(day("2026-03-10", FlowIntensity.LIGHT)).single()
        assertEquals(period("2026-03-10", "2026-03-10"), p)
        assertEquals(1, p.lengthDays)
    }

    @Test fun consecutiveFlowDaysFormOnePeriodWithDerivedStartAndEnd() {
        val periods = run(
            day("2026-03-10", FlowIntensity.MEDIUM), day("2026-03-11", FlowIntensity.HEAVY),
            day("2026-03-12", FlowIntensity.LIGHT), day("2026-03-13", FlowIntensity.SPOTTING),
        )
        assertEquals(listOf(period("2026-03-10", "2026-03-13")), periods)
        assertEquals(4, periods.single().lengthDays)
    }

    @Test fun everyIntensityExceptNoneCountsAsFlow() {
        FlowIntensity.entries.forEach { f ->
            val periods = run(day("2026-03-10", f))
            assertEquals("$f", f != FlowIntensity.NONE, periods.isNotEmpty())
        }
    }

    @Test fun aRecordedNoneDayBreaksAPeriod() {
        val periods = run(
            day("2026-03-10", FlowIntensity.MEDIUM), day("2026-03-11", FlowIntensity.NONE),
            day("2026-03-12", FlowIntensity.MEDIUM),
        )
        assertEquals(listOf(period("2026-03-10", "2026-03-10"), period("2026-03-12", "2026-03-12")), periods)
    }

    @Test fun aMissingDateBreaksAPeriod() {
        val periods = run(day("2026-03-10", FlowIntensity.MEDIUM), day("2026-03-12", FlowIntensity.MEDIUM))
        assertEquals(listOf(period("2026-03-10", "2026-03-10"), period("2026-03-12", "2026-03-12")), periods)
    }

    @Test fun noneDaysAloneNeverMakeAPeriod() {
        assertEquals(emptyList<Period>(), run(day("2026-03-10", FlowIntensity.NONE), day("2026-03-11", FlowIntensity.NONE)))
    }

    @Test fun aNoneDayWithSymptomsAndANoteStillIsNotFlow() {
        val noneWithDetails = day("2026-03-11", FlowIntensity.NONE, setOf(Symptom.CRAMPS), note = "pain, but no bleeding")
        assertEquals(emptyList<Period>(), run(noneWithDetails))
    }

    @Test fun aFlowDayWithTagsAndANoteIsStillJustAFlowDay() {
        val periods = run(day("2026-03-10", FlowIntensity.LIGHT, setOf(Symptom.CRAMPS, Symptom.FATIGUE), "ok"))
        assertEquals(listOf(period("2026-03-10", "2026-03-10")), periods)
    }

    @Test fun periodsCrossMonthBoundaries() {
        val periods = run(
            day("2026-01-30", FlowIntensity.LIGHT), day("2026-01-31", FlowIntensity.MEDIUM),
            day("2026-02-01", FlowIntensity.HEAVY), day("2026-02-02", FlowIntensity.LIGHT),
        )
        assertEquals(listOf(period("2026-01-30", "2026-02-02")), periods)
    }

    @Test fun periodsCrossYearBoundaries() {
        val periods = run(day("2025-12-31", FlowIntensity.LIGHT), day("2026-01-01", FlowIntensity.LIGHT))
        assertEquals(listOf(period("2025-12-31", "2026-01-01")), periods)
    }

    @Test fun leapDayIsAnOrdinaryDay() {
        val periods = run(day("2028-02-28", FlowIntensity.LIGHT), day("2028-02-29", FlowIntensity.LIGHT), day("2028-03-01", FlowIntensity.LIGHT))
        assertEquals(listOf(period("2028-02-28", "2028-03-01")), periods)
        assertEquals(3, periods.single().lengthDays)
    }

    @Test fun inputOrderDoesNotMatter() {
        val shuffled = run(
            day("2026-03-12", FlowIntensity.LIGHT), day("2026-03-10", FlowIntensity.LIGHT), day("2026-03-11", FlowIntensity.LIGHT),
        )
        assertEquals(listOf(period("2026-03-10", "2026-03-12")), shuffled)
    }

    @Test fun duplicateDatesAreHarmless() {
        val periods = run(day("2026-03-10", FlowIntensity.LIGHT), day("2026-03-10", FlowIntensity.HEAVY), day("2026-03-11", FlowIntensity.LIGHT))
        assertEquals(listOf(period("2026-03-10", "2026-03-11")), periods)
    }

    @Test fun severalPeriodsAreReturnedOldestFirst() {
        val periods = run(
            day("2026-05-02", FlowIntensity.LIGHT), day("2026-03-02", FlowIntensity.LIGHT), day("2026-04-02", FlowIntensity.LIGHT),
            day("2026-03-03", FlowIntensity.LIGHT),
        )
        assertEquals(listOf(period("2026-03-02", "2026-03-03"), period("2026-04-02", "2026-04-02"), period("2026-05-02", "2026-05-02")), periods)
        assertTrue(periods.zipWithNext().all { (a, b) -> a.start.isBefore(b.start) })
    }

    @Test fun aPeriodKnowsWhichDatesAndRangesItCovers() {
        val p = period("2026-03-10", "2026-03-13")
        assertTrue(d("2026-03-10") in p && d("2026-03-13") in p)
        assertTrue(d("2026-03-09") !in p && d("2026-03-14") !in p)
        assertTrue(p.overlaps(d("2026-03-13")..d("2026-03-20")))
        assertTrue(p.overlaps(d("2026-03-01")..d("2026-03-10")))
        assertTrue(!p.overlaps(d("2026-03-14")..d("2026-03-20")))
        assertTrue(!p.overlaps(d("2026-03-01")..d("2026-03-09")))
    }

    @Test fun aPeriodCannotEndBeforeItStarts() {
        assertThrows(IllegalArgumentException::class.java) { period("2026-03-10", "2026-03-09") }
    }
}
