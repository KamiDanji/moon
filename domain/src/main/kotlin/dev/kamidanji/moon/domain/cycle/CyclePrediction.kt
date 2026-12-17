package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * An estimate of when the next period starts, worked out only from the user's own logged periods.
 *
 * It is a plain average, not a medical statement: it says nothing about fertility or ovulation, and it is shown as a
 * range ([earliest]..[latest]) so it does not look more exact than it is.
 */
data class CyclePrediction(
    /** The most likely start: the last logged start plus the average cycle length. */
    val nextStart: LocalDate,
    /** The start if the next cycle is as short as the shortest recent one. */
    val earliest: LocalDate,
    /** The start if the next cycle is as long as the longest recent one. */
    val latest: LocalDate,
    val averageCycleDays: Int,
    /** How many complete cycles the estimate is based on. */
    val basedOnCycles: Int,
    /** The start of the most recent logged period, which the estimate counts from. */
    val lastStart: LocalDate,
)

/** The prediction rules. Pure, so it is easy to test; it never touches storage. */
object CyclePredictor {
    /** Fewer complete cycles than this and Moon will not guess. */
    const val MIN_CYCLES = 2

    /** Only the most recent cycles count, so an old habit does not outweigh the current one. */
    const val MAX_CYCLES = 6

    /** Gaps outside this range are not treated as a cycle: shorter ones are usually one period logged in two parts,
     * longer ones usually mean months that were never logged. */
    const val MIN_CYCLE_DAYS = 15
    const val MAX_CYCLE_DAYS = 90

    /**
     * @param periods periods derived from the logged days, in any order.
     * @return null until there are at least [MIN_CYCLES] plausible complete cycles.
     */
    fun predict(periods: Collection<Period>): CyclePrediction? {
        val cycles = recentCycleLengths(periods)
        if (cycles.size < MIN_CYCLES) return null
        val average = roundedMean(cycles)
        val last = periods.maxOf { it.start }
        return CyclePrediction(
            nextStart = last.plusDays(average.toLong()),
            earliest = last.plusDays(cycles.min().toLong()),
            latest = last.plusDays(cycles.max().toLong()),
            averageCycleDays = average,
            basedOnCycles = cycles.size,
            lastStart = last,
        )
    }

    /**
     * The lengths in days of the most recent plausible cycles, oldest first. Shared with Insights so that what the
     * estimate is based on and what Insights shows can never disagree.
     */
    internal fun recentCycleLengths(periods: Collection<Period>): List<Int> {
        val starts = periods.map { it.start }.distinct().sorted()
        return starts.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b).toInt() }
            .filter { it in MIN_CYCLE_DAYS..MAX_CYCLE_DAYS }
            .takeLast(MAX_CYCLES)
    }

    /** The mean, rounded half up. */
    internal fun roundedMean(values: List<Int>): Int = (values.sum() * 2 + values.size) / (values.size * 2)
}
