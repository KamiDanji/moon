package dev.kamidanji.moon

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleRepository
import dev.kamidanji.moon.domain.cycle.Period
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.withTimeout

/**
 * A [CycleRepository] that follows the encrypted database as the app locks and unlocks.
 *
 * The database only exists while the app is unlocked, and it opens a moment after the unlock itself. While it is
 * closed, observations emit nothing (so the UI keeps showing "loading" instead of a wrong "no data"); when it
 * opens they start; when it closes they stop. Writes wait briefly for an open database and fail otherwise, never
 * silently dropping data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveCycleRepository<D : Any>(
    private val database: StateFlow<D?>,
    private val writeWaitMs: Long = 5_000L,
    private val open: (D) -> CycleRepository,
) : CycleRepository {

    private fun <T> observing(block: (CycleRepository) -> Flow<T>): Flow<T> =
        database.flatMapLatest { db -> if (db == null) emptyFlow() else block(open(db)) }

    override fun observeDay(date: LocalDate): Flow<CycleDay?> = observing { it.observeDay(date) }
    override fun observeDays(range: ClosedRange<LocalDate>): Flow<List<CycleDay>> = observing { it.observeDays(range) }
    override fun observeMostRecentPeriod(): Flow<Period?> = observing { it.observeMostRecentPeriod() }
    override fun observePeriods(range: ClosedRange<LocalDate>): Flow<List<Period>> = observing { it.observePeriods(range) }

    override suspend fun upsert(day: CycleDay) = open(awaitDatabase()).upsert(day)
    override suspend fun delete(date: LocalDate) = open(awaitDatabase()).delete(date)
    override suspend fun allDays(): List<CycleDay> = open(awaitDatabase()).allDays()
    override suspend fun replaceAll(days: List<CycleDay>) = open(awaitDatabase()).replaceAll(days)

    private suspend fun awaitDatabase(): D = withTimeout(writeWaitMs) { database.filterNotNull().first() }
}
