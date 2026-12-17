package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * Access to recorded cycle days. Implemented in the data layer on top of the encrypted database, which is only
 * available while the app is unlocked.
 *
 * Period functions look at the *whole* history, not just the requested window, so a period that began before the
 * window (or continues after it) is reported with its true start and end.
 */
interface CycleRepository {
    /** The record for [date], or null if that day was never logged. A logged "no bleeding" day is a non-null [CycleDay]. */
    fun observeDay(date: LocalDate): Flow<CycleDay?>

    /** Logged days with dates in [range] (inclusive), oldest first. Unlogged days are simply absent. */
    fun observeDays(range: ClosedRange<LocalDate>): Flow<List<CycleDay>>

    /** The period with the latest start date anywhere in the history, or null if there has never been a flow day. */
    fun observeMostRecentPeriod(): Flow<Period?>

    /** Periods that overlap [range] (inclusive), oldest first, each with its true start and end. */
    fun observePeriods(range: ClosedRange<LocalDate>): Flow<List<Period>>

    /** Inserts or replaces the record for `day.date`. */
    suspend fun upsert(day: CycleDay)

    /** Removes the record for [date], returning the day to "not logged". */
    suspend fun delete(date: LocalDate)

    /** Every logged day, oldest first. A snapshot, used for export. */
    suspend fun allDays(): List<CycleDay>

    /**
     * Replaces the whole history with [days] as one all-or-nothing step: if anything fails, the previous history is
     * still there, unchanged. [days] must not contain two entries for one date.
     */
    suspend fun replaceAll(days: List<CycleDay>)
}
