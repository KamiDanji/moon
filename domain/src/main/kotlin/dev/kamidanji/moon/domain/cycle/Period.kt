package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * A run of consecutive flow days. Always derived from [CycleDay] records, never stored.
 * [start] and [end] are the first and last flow dates, both inclusive.
 */
data class Period(val start: LocalDate, val end: LocalDate) {
    init {
        require(!end.isBefore(start)) { "a period cannot end before it starts" }
    }

    val lengthDays: Int get() = (ChronoUnit.DAYS.between(start, end) + 1).toInt()

    operator fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)

    /** True if any day of this period falls inside [range] (inclusive). */
    fun overlaps(range: ClosedRange<LocalDate>): Boolean = !end.isBefore(range.start) && !start.isAfter(range.endInclusive)
}
