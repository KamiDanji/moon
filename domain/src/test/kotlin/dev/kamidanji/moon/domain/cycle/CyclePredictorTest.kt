package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CyclePredictorTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun p(start: String, length: Int = 4) = Period(d(start), d(start).plusDays(length - 1L))

    /** Periods starting [gaps] days apart, beginning at [first]. */
    private fun chain(first: String, vararg gaps: Int): List<Period> {
        var at = d(first)
        val out = mutableListOf(Period(at, at.plusDays(3)))
        for (g in gaps) { at = at.plusDays(g.toLong()); out += Period(at, at.plusDays(3)) }
        return out
    }

    @Test fun noPeriodsNoPrediction() = assertNull(CyclePredictor.predict(emptyList()))

    @Test fun onePeriodIsNotEnough() = assertNull(CyclePredictor.predict(listOf(p("2026-01-01"))))

    @Test fun twoPeriodsIsOnlyOneCycleSoStillNoPrediction() = assertNull(CyclePredictor.predict(chain("2026-01-01", 28)))

    @Test fun threePeriodsGiveTwoCyclesAndAPrediction() {
        val r = CyclePredictor.predict(chain("2026-01-01", 28, 28))!!
        assertEquals(2, r.basedOnCycles)
        assertEquals(28, r.averageCycleDays)
        assertEquals(d("2026-02-26"), r.lastStart)
        assertEquals(d("2026-03-26"), r.nextStart)
    }

    @Test fun theNextStartCountsFromTheLatestStartNotTheFirst() {
        val r = CyclePredictor.predict(chain("2026-01-01", 30, 30, 30))!!
        assertEquals(d("2026-01-01").plusDays(90), r.lastStart)
        assertEquals(r.lastStart.plusDays(30), r.nextStart)
    }

    @Test fun rangeIsShortestToLongestRecentCycle() {
        val r = CyclePredictor.predict(chain("2026-01-01", 26, 30, 28))!!
        assertEquals(r.lastStart.plusDays(26), r.earliest)
        assertEquals(r.lastStart.plusDays(30), r.latest)
        assertEquals(28, r.averageCycleDays)
        assertEquals("the most likely start uses the average, between the two ends", r.lastStart.plusDays(28), r.nextStart)
    }

    @Test fun averageRoundsHalfUp() {
        // 27 and 28 average 27.5, which rounds to 28.
        assertEquals(28, CyclePredictor.predict(chain("2026-01-01", 27, 28))!!.averageCycleDays)
        // 27, 27, 28 average 27.33, which rounds to 27.
        assertEquals(27, CyclePredictor.predict(chain("2026-01-01", 27, 27, 28))!!.averageCycleDays)
        // 27, 28, 28 average 27.67, which rounds to 28.
        assertEquals(28, CyclePredictor.predict(chain("2026-01-01", 27, 28, 28))!!.averageCycleDays)
    }

    @Test fun onlyTheSixMostRecentCyclesCount() {
        // Eight cycles: two old 40-day ones followed by six 28-day ones.
        val r = CyclePredictor.predict(chain("2025-01-01", 40, 40, 28, 28, 28, 28, 28, 28))!!
        assertEquals(6, r.basedOnCycles)
        assertEquals(28, r.averageCycleDays)
        assertEquals(r.lastStart.plusDays(28), r.earliest)
        assertEquals(r.lastStart.plusDays(28), r.latest)
    }

    @Test fun aGapThatIsTooShortIsIgnoredAsASplitPeriod() {
        // 28, 6 (one period logged in two parts), 28, 28: the 6 is not a cycle.
        val r = CyclePredictor.predict(chain("2026-01-01", 28, 6, 28, 28))!!
        assertEquals(3, r.basedOnCycles)
        assertEquals(28, r.averageCycleDays)
    }

    @Test fun aGapThatIsTooLongIsIgnoredAsMissingMonths() {
        val r = CyclePredictor.predict(chain("2026-01-01", 28, 120, 28, 28))!!
        assertEquals(3, r.basedOnCycles)
        assertEquals(28, r.averageCycleDays)
    }

    @Test fun theBoundariesOfAPlausibleCycleAreInclusive() {
        assertNotNull(CyclePredictor.predict(chain("2026-01-01", 15, 15)))
        assertNotNull(CyclePredictor.predict(chain("2026-01-01", 90, 90)))
        assertNull(CyclePredictor.predict(chain("2026-01-01", 14, 14)))
        assertNull(CyclePredictor.predict(chain("2026-01-01", 91, 91)))
    }

    @Test fun ifTooFewPlausibleCyclesRemainThereIsNoPrediction() {
        assertNull(CyclePredictor.predict(chain("2026-01-01", 28, 120, 6)))
    }

    @Test fun inputOrderAndDuplicateStartsDoNotMatter() {
        val sorted = chain("2026-01-01", 28, 29, 27)
        val shuffled = (sorted + sorted.first()).shuffled(java.util.Random(7))
        assertEquals(CyclePredictor.predict(sorted), CyclePredictor.predict(shuffled))
    }

    @Test fun periodLengthDoesNotAffectThePrediction() {
        val short = listOf(p("2026-01-01", 2), p("2026-01-29", 2), p("2026-02-26", 2))
        val long = listOf(p("2026-01-01", 9), p("2026-01-29", 9), p("2026-02-26", 9))
        assertEquals(CyclePredictor.predict(short), CyclePredictor.predict(long))
    }

    @Test fun worksAcrossYearEndAndLeapDay() {
        val r = CyclePredictor.predict(chain("2027-12-20", 28, 28))!!
        assertEquals(d("2028-02-14"), r.lastStart)
        assertEquals(d("2028-03-13"), r.nextStart) // 2028 is a leap year: 29 days in February
    }

    @Test fun anOverduePredictionIsStillReportedForTheCallerToJudge() {
        val r = CyclePredictor.predict(chain("2020-01-01", 28, 28))!!
        assertEquals(d("2020-03-25"), r.nextStart)
    }
}
