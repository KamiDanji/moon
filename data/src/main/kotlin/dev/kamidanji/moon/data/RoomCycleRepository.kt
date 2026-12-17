package dev.kamidanji.moon.data

import dev.kamidanji.moon.core.database.CycleDayDao
import dev.kamidanji.moon.domain.cycle.ConsecutiveFlowDays
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleRepository
import dev.kamidanji.moon.domain.cycle.Period
import dev.kamidanji.moon.domain.cycle.PeriodGrouping
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * [CycleRepository] on top of the encrypted Room database. Only usable while the database is open (app unlocked).
 *
 * Periods are never stored. They are derived from every flow day in the whole history on each change, so a period
 * crossing a month (or year) boundary always has its true start and end, whatever window is asked for.
 */
class RoomCycleRepository(
    private val dao: CycleDayDao,
    private val grouping: PeriodGrouping = ConsecutiveFlowDays,
) : CycleRepository {

    override fun observeDay(date: LocalDate): Flow<CycleDay?> =
        dao.observeDay(date.toString()).map { it?.toDomainOrNull() }.distinctUntilChanged()

    override fun observeDays(range: ClosedRange<LocalDate>): Flow<List<CycleDay>> =
        dao.observeRange(range.start.toString(), range.endInclusive.toString())
            .map { rows -> rows.mapNotNull { it.toDomainOrNull() } }
            .distinctUntilChanged()

    override fun observeMostRecentPeriod(): Flow<Period?> = allPeriods().map { it.lastOrNull() }.distinctUntilChanged()

    override fun observePeriods(range: ClosedRange<LocalDate>): Flow<List<Period>> =
        allPeriods().map { periods -> periods.filter { it.overlaps(range) } }.distinctUntilChanged()

    override suspend fun upsert(day: CycleDay) = dao.upsert(day.toEntity())

    override suspend fun delete(date: LocalDate) = dao.delete(date.toString())

    override suspend fun allDays(): List<CycleDay> = dao.getAll().mapNotNull { it.toDomainOrNull() }

    override suspend fun replaceAll(days: List<CycleDay>) {
        require(days.map { it.date }.toSet().size == days.size) { "duplicate dates" }
        dao.replaceAll(days.map { it.toEntity() })
    }

    private fun allPeriods(): Flow<List<Period>> =
        dao.observeFlowDays().map { rows -> grouping.derive(rows.mapNotNull { it.toDomainOrNull() }) }
}
