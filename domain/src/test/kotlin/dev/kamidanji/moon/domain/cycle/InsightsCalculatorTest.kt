package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightsCalculatorTest {
    private val today = LocalDate.parse("2026-06-30")
    private fun d(s: String) = LocalDate.parse(s)
    private fun summarize(days: List<CycleDay>, on: LocalDate = today) = InsightsCalculator.summarize(days, on)

    private fun flow(start: String, length: Int = 4): List<CycleDay> =
        (0 until length).map { CycleDay(d(start).plusDays(it.toLong()), FlowIntensity.MEDIUM) }

    private fun tagged(date: LocalDate, vararg symptoms: Symptom, moods: Set<Mood> = emptySet()) =
        CycleDay(date, FlowIntensity.NONE, symptoms.toSet(), moods)

    // ------------------------------------------------------------------ empty

    @Test fun nothingLoggedIsEmpty() {
        val s = summarize(emptyList())
        assertTrue(s.isEmpty)
        assertNull(s.cycles); assertNull(s.periods)
        assertTrue(s.topSymptoms.isEmpty()); assertTrue(s.topMoods.isEmpty())
        assertEquals(LoggingCoverage(0, 30), s.coverage)
    }

    @Test fun oneLoggedDayIsNotEmpty() = assertFalse(summarize(listOf(CycleDay(today, FlowIntensity.NONE))).isEmpty)

    // ------------------------------------------------------------------ cycles

    @Test fun oneCycleIsNotEnoughToDescribe() {
        assertNull(summarize(flow("2026-04-01") + flow("2026-04-29")).cycles)
    }

    @Test fun twoCyclesAreSummarisedWithAverageShortestAndLongest() {
        val s = summarize(flow("2026-03-01") + flow("2026-03-29") + flow("2026-04-29")).cycles!!
        assertEquals(listOf(28, 31), s.lengths)
        assertEquals(30, s.average) // 29.5 rounds half up
        assertEquals(28, s.shortest); assertEquals(31, s.longest)
    }

    @Test fun cycleLengthsAreOldestFirstAndKeepOnlyTheLastSix() {
        val starts = generateSequence(d("2025-10-01")) { it.plusDays(28) }.take(9).toList()
        val gaps = starts.map { s -> s }.let { list -> list.indices.map { flow(list[it].toString()) }.flatten() }
        val s = summarize(gaps, d("2026-06-30")).cycles!!
        assertEquals(6, s.lengths.size)
        assertEquals(List(6) { 28 }, s.lengths)
    }

    @Test fun implausibleGapsAreLeftOutExactlyLikeTheEstimate() {
        // 10 days apart (one period logged in two parts) and 120 days apart (months never logged) are not cycles.
        val days = flow("2026-01-01") + flow("2026-01-29") + flow("2026-02-08") + flow("2026-02-26") + flow("2026-06-26")
        val s = summarize(days).cycles!!
        assertEquals(listOf(28, 18), s.lengths)
        val periods = ConsecutiveFlowDays.derive(days)
        assertEquals(CyclePredictor.predict(periods)!!.averageCycleDays, s.average)
        assertEquals(CyclePredictor.predict(periods)!!.basedOnCycles, s.lengths.size)
    }

    @Test fun theCycleBoundariesAre15And90DaysInclusive() {
        val days = flow("2026-01-01") + flow("2026-01-16") + flow("2026-04-16") // 15 then 90
        assertEquals(listOf(15, 90), summarize(days).cycles!!.lengths)
        val outside = flow("2026-01-01") + flow("2026-01-15") + flow("2026-04-16") // 14 then 91
        assertNull(summarize(outside).cycles)
    }

    // ------------------------------------------------------------------ periods

    @Test fun finishedPeriodLengthsAreSummarised() {
        val days = flow("2026-03-01", 4) + flow("2026-03-29", 6) + flow("2026-04-26", 5)
        val s = summarize(days).periods!!
        assertEquals(listOf(4, 6, 5), s.lengths)
        assertEquals(5, s.average); assertEquals(4, s.shortest); assertEquals(6, s.longest)
    }

    @Test fun theAveragePeriodLengthRoundsHalfUp() {
        val s = summarize(flow("2026-03-01", 4) + flow("2026-03-29", 5)).periods!!
        assertEquals(5, s.average) // 4.5
    }

    @Test fun aPeriodThatMayStillBeGoingIsNotCounted() {
        val earlier = flow("2026-05-01", 4)
        // ends today, yesterday: may continue, so not finished
        assertEquals(listOf(4), summarize(earlier + flow("2026-06-27", 4)).periods!!.lengths) // ends 2026-06-30 = today
        assertEquals(listOf(4), summarize(earlier + flow("2026-06-26", 4)).periods!!.lengths) // ends 06-29 = yesterday
        assertEquals(listOf(4, 4), summarize(earlier + flow("2026-06-25", 4)).periods!!.lengths) // ends 06-28: finished
    }

    @Test fun onlyAnOngoingPeriodGivesNoPeriodStats() {
        assertNull(summarize(flow("2026-06-28", 3)).periods)
    }

    @Test fun onlyTheLastSixPeriodsAreListed() {
        val days = (0 until 8).flatMap { flow(d("2026-01-01").plusDays(28L * it).toString(), 2 + it % 3) }
        val s = summarize(days).periods!!
        assertEquals(6, s.lengths.size)
    }

    // ------------------------------------------------------------------ symptoms and moods

    @Test fun symptomsAreCountedByDayMostFrequentFirst() {
        val days = listOf(
            tagged(d("2026-06-01"), Symptom.CRAMPS, Symptom.HEADACHE),
            tagged(d("2026-06-02"), Symptom.CRAMPS),
            tagged(d("2026-06-03"), Symptom.CRAMPS, Symptom.FATIGUE),
            tagged(d("2026-06-04"), Symptom.HEADACHE),
        )
        assertEquals(
            listOf(TagCount(Symptom.CRAMPS, 3), TagCount(Symptom.HEADACHE, 2), TagCount(Symptom.FATIGUE, 1)),
            summarize(days).topSymptoms,
        )
    }

    @Test fun tiesAreBrokenInAFixedOrderSoTheListNeverShuffles() {
        val days = listOf(tagged(d("2026-06-01"), Symptom.FATIGUE, Symptom.CRAMPS, Symptom.ACNE))
        val tags = summarize(days).topSymptoms.map { it.tag }
        assertEquals(tags.sortedBy { it.ordinal }, tags)
    }

    @Test fun onlyTheTopFiveAreListed() {
        val days = Symptom.entries.take(7).mapIndexed { i, s -> tagged(d("2026-06-01").plusDays(i.toLong()), s) }
        assertEquals(5, summarize(days).topSymptoms.size)
    }

    @Test fun tagsOlderThanNinetyDaysAreIgnoredAndTheEdgeDayCounts() {
        val edge = today.minusDays(89) // inside
        val old = today.minusDays(90) // outside
        val s = summarize(listOf(tagged(edge, Symptom.CRAMPS), tagged(old, Symptom.CRAMPS, Symptom.ACNE)))
        assertEquals(listOf(TagCount(Symptom.CRAMPS, 1)), s.topSymptoms)
    }

    @Test fun moodsAreCountedTheSameWay() {
        val days = listOf(
            CycleDay(d("2026-06-01"), FlowIntensity.NONE, moods = setOf(Mood.entries[0], Mood.entries[1])),
            CycleDay(d("2026-06-02"), FlowIntensity.NONE, moods = setOf(Mood.entries[1])),
        )
        assertEquals(listOf(TagCount(Mood.entries[1], 2), TagCount(Mood.entries[0], 1)), summarize(days).topMoods)
    }

    @Test fun daysWithoutTagsAddNothing() {
        assertTrue(summarize(listOf(CycleDay(today, FlowIntensity.LIGHT))).topSymptoms.isEmpty())
    }

    // ------------------------------------------------------------------ coverage

    @Test fun coverageCountsDistinctLoggedDaysInTheLastThirty() {
        val days = (0 until 10).map { CycleDay(today.minusDays(it * 2L), FlowIntensity.NONE) } // 10 days within 18 days
        assertEquals(LoggingCoverage(10, 30), summarize(days).coverage)
    }

    @Test fun coverageWindowEdgeIsTwentyNineDaysBack() {
        val inside = CycleDay(today.minusDays(29), FlowIntensity.NONE)
        val outside = CycleDay(today.minusDays(30), FlowIntensity.NONE)
        assertEquals(1, summarize(listOf(inside, outside)).coverage.loggedDays)
    }

    @Test fun duplicateRecordsForOneDateCountOnce() {
        val days = listOf(CycleDay(today, FlowIntensity.NONE), CycleDay(today, FlowIntensity.LIGHT))
        assertEquals(1, summarize(days).coverage.loggedDays)
    }

    // ------------------------------------------------------------------ future days

    @Test fun daysAfterTodayAreIgnoredEverywhere() {
        val future = today.plusDays(1)
        val s = summarize(listOf(tagged(future, Symptom.CRAMPS), CycleDay(future, FlowIntensity.HEAVY)))
        assertTrue(s.isEmpty)
    }

    @Test fun theSummaryIsTheSameWhateverOrderTheDaysArriveIn() {
        val days = flow("2026-03-01") + flow("2026-03-29") + flow("2026-04-29") + listOf(tagged(d("2026-05-01"), Symptom.CRAMPS))
        assertEquals(summarize(days), summarize(days.reversed()))
        assertNotNull(summarize(days).cycles)
    }
}
