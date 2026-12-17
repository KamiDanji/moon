package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate

/**
 * Turns recorded days into [Period]s.
 *
 * This is the only place that decides what a period is. It is an interface so that more sophisticated grouping
 * rules (for example tolerating a one-day gap) can be introduced later without touching the database model:
 * periods are never persisted, only recomputed from [CycleDay] records.
 */
fun interface PeriodGrouping {
    /** Periods in ascending order of start date. Input order and duplicates do not matter. */
    fun derive(days: Collection<CycleDay>): List<Period>
}

/**
 * The V1 rules:
 *  - a day with any intensity other than NONE is a flow day;
 *  - consecutive flow days form one period;
 *  - a recorded NONE day breaks a period, and so does a missing date;
 *  - start and end are the first and last flow dates.
 *
 * Notes, symptoms and moods have no effect.
 */
object ConsecutiveFlowDays : PeriodGrouping {
    override fun derive(days: Collection<CycleDay>): List<Period> {
        val flowDates: List<LocalDate> = days.asSequence().filter { it.flow.isFlow }.map { it.date }.distinct().sorted().toList()
        if (flowDates.isEmpty()) return emptyList()

        val periods = ArrayList<Period>()
        var start = flowDates.first()
        var previous = start
        for (date in flowDates.drop(1)) {
            if (date != previous.plusDays(1)) { // a gap: either a NONE day or an unlogged day sits between them
                periods += Period(start, previous)
                start = date
            }
            previous = date
        }
        periods += Period(start, previous)
        return periods
    }
}
