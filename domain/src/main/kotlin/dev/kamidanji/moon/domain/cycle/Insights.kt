package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate

/** How many days a symptom or mood was logged. */
data class TagCount<T>(val tag: T, val days: Int)

/** Lengths of recent complete cycles, in days, oldest first. */
data class CycleLengthStats(val lengths: List<Int>, val average: Int, val shortest: Int, val longest: Int)

/** Lengths of recent finished periods, in days, oldest first. */
data class PeriodLengthStats(val lengths: List<Int>, val average: Int, val shortest: Int, val longest: Int)

/** How many of the last [windowDays] days have any record. */
data class LoggingCoverage(val loggedDays: Int, val windowDays: Int)

/**
 * What Insights shows. Everything here is a count or an average of what the user logged: no scores, no judgement of
 * what is normal, and nothing about fertility or health.
 */
data class InsightsSummary(
    /** Null until there are at least [CyclePredictor.MIN_CYCLES] plausible complete cycles. */
    val cycles: CycleLengthStats?,
    /** Null until at least one period has finished. */
    val periods: PeriodLengthStats?,
    val topSymptoms: List<TagCount<Symptom>>,
    val topMoods: List<TagCount<Mood>>,
    val coverage: LoggingCoverage,
) {
    /** True when nothing has been logged at all, so there is nothing to describe. */
    val isEmpty: Boolean get() = cycles == null && periods == null && topSymptoms.isEmpty() && topMoods.isEmpty() && coverage.loggedDays == 0
}

/** The Insights rules. Pure, so it is easy to test; it never touches storage. */
object InsightsCalculator {
    /** Most symptoms and moods listed. */
    const val TOP_TAGS = 5

    /** Symptom and mood counts cover this many days up to and including today. */
    const val TAG_WINDOW_DAYS = 90

    /** Coverage looks at this many days up to and including today. */
    const val COVERAGE_WINDOW_DAYS = 30

    /** Only the most recent periods are listed, matching [CyclePredictor.MAX_CYCLES]. */
    const val MAX_PERIODS = 6

    /**
     * @param days every logged day, in any order.
     * @param today the user's local date. Days after it are ignored.
     */
    fun summarize(days: Collection<CycleDay>, today: LocalDate, grouping: PeriodGrouping = ConsecutiveFlowDays): InsightsSummary {
        val known = days.filter { !it.date.isAfter(today) }
        val periods = grouping.derive(known)
        return InsightsSummary(
            cycles = cycleStats(periods),
            periods = periodStats(periods, today),
            topSymptoms = topTags(known, today) { it.symptoms },
            topMoods = topTags(known, today) { it.moods },
            coverage = coverage(known, today),
        )
    }

    private fun cycleStats(periods: List<Period>): CycleLengthStats? {
        val lengths = CyclePredictor.recentCycleLengths(periods)
        if (lengths.size < CyclePredictor.MIN_CYCLES) return null
        return CycleLengthStats(lengths, CyclePredictor.roundedMean(lengths), lengths.min(), lengths.max())
    }

    /**
     * A period that ended yesterday or today may still be going (today may not be logged yet), so only periods that
     * ended before yesterday count as finished.
     */
    private fun periodStats(periods: List<Period>, today: LocalDate): PeriodLengthStats? {
        val finished = periods.filter { it.end.isBefore(today.minusDays(1)) }.takeLast(MAX_PERIODS).map { it.lengthDays }
        if (finished.isEmpty()) return null
        return PeriodLengthStats(finished, CyclePredictor.roundedMean(finished), finished.min(), finished.max())
    }

    private fun <T : Enum<T>> topTags(days: List<CycleDay>, today: LocalDate, tags: (CycleDay) -> Set<T>): List<TagCount<T>> {
        val first = today.minusDays(TAG_WINDOW_DAYS - 1L)
        val counts = LinkedHashMap<T, Int>()
        for (day in days) {
            if (day.date.isBefore(first)) continue
            for (tag in tags(day)) counts[tag] = (counts[tag] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<T, Int>> { it.value }.thenBy { it.key.ordinal })
            .take(TOP_TAGS)
            .map { TagCount(it.key, it.value) }
    }

    private fun coverage(days: List<CycleDay>, today: LocalDate): LoggingCoverage {
        val first = today.minusDays(COVERAGE_WINDOW_DAYS - 1L)
        val logged = days.asSequence().map { it.date }.filter { !it.isBefore(first) }.distinct().count()
        return LoggingCoverage(logged, COVERAGE_WINDOW_DAYS)
    }
}
