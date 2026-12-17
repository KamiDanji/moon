package dev.kamidanji.moon.domain.cycle

import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

sealed interface LogDayResult {
    data object Saved : LogDayResult
    data object NoteTooLong : LogDayResult
    data object DateInFuture : LogDayResult
}

/** Records (or replaces) a day. A NONE day with tags or a note is valid, and so is a bare NONE day. */
class LogDay(private val repository: CycleRepository, private val clock: Clock) {
    suspend operator fun invoke(day: CycleDay): LogDayResult {
        if (day.note.length > CycleDay.MAX_NOTE_LENGTH) return LogDayResult.NoteTooLong
        if (day.date.isAfter(LocalDate.now(clock))) return LogDayResult.DateInFuture
        repository.upsert(day)
        return LogDayResult.Saved
    }
}

/** Returns a day to "not logged". */
class ClearDay(private val repository: CycleRepository) {
    suspend operator fun invoke(date: LocalDate) = repository.delete(date)
}

/** Everything the calendar needs for one month. */
data class CalendarMonth(
    val month: YearMonth,
    /** Logged days in this month, by date. */
    val days: Map<LocalDate, CycleDay>,
    /** Periods touching this month, with their true start and end (which may lie in neighbouring months). */
    val periods: List<Period>,
) {
    fun isFlowDay(date: LocalDate): Boolean = periods.any { date in it }
}

class ObserveCalendarMonth(private val repository: CycleRepository) {
    operator fun invoke(month: YearMonth): Flow<CalendarMonth> {
        val range = month.atDay(1)..month.atEndOfMonth()
        return combine(repository.observeDays(range), repository.observePeriods(range)) { days, periods ->
            CalendarMonth(month, days.associateBy { it.date }, periods)
        }
    }
}

/** What the home screen shows. */
data class HomeSummary(
    val today: LocalDate,
    /** Today's record, or null if today has not been logged. */
    val todayLog: CycleDay?,
    /** The most recent period in the whole history, even if it was months ago. */
    val mostRecentPeriod: Period?,
    /** An estimate of the next period from the logged history, or null when there is not enough to estimate. */
    val estimate: CyclePrediction? = null,
)

/** Everything Insights describes, recomputed whenever a logged day changes. */
class ObserveInsights(private val repository: CycleRepository) {
    operator fun invoke(today: LocalDate): Flow<InsightsSummary> =
        repository.observeDays(LocalDate.of(1900, 1, 1)..LocalDate.of(2200, 12, 31))
            .map { days -> InsightsCalculator.summarize(days, today) }
            .distinctUntilChanged()
}

class ObserveHomeSummary(private val repository: CycleRepository) {
    operator fun invoke(today: LocalDate): Flow<HomeSummary> =
        combine(
            repository.observeDay(today),
            repository.observeMostRecentPeriod(),
            repository.observePeriods(LocalDate.of(1900, 1, 1)..LocalDate.of(2200, 12, 31)),
        ) { day, period, periods ->
            HomeSummary(today, day, period, CyclePredictor.predict(periods))
        }
}
