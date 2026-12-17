package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory [CycleRepository] that follows the documented semantics. For tests and previews; it is not a
 * product storage and holds nothing across process restarts.
 */
class InMemoryCycleRepository(initial: List<CycleDay> = emptyList()) : CycleRepository {
    private val store = MutableStateFlow(initial.associateBy { it.date })
    /** Every day passed to [upsert], in order, so tests can check what was (not) saved. */
    val upserts = mutableListOf<CycleDay>()

    override fun observeDay(date: LocalDate): Flow<CycleDay?> = store.map { it[date] }

    override fun observeDays(range: ClosedRange<LocalDate>): Flow<List<CycleDay>> =
        store.map { all -> all.values.filter { it.date in range }.sortedBy { it.date } }

    private fun periods(all: Map<LocalDate, CycleDay>) = ConsecutiveFlowDays.derive(all.values) // always the whole history

    override fun observeMostRecentPeriod(): Flow<Period?> = store.map { periods(it).lastOrNull() }

    override fun observePeriods(range: ClosedRange<LocalDate>): Flow<List<Period>> =
        store.map { all -> periods(all).filter { it.overlaps(range) } }

    override suspend fun upsert(day: CycleDay) { upserts += day; store.value = store.value + (day.date to day) }

    override suspend fun delete(date: LocalDate) { store.value = store.value - date }

    override suspend fun allDays(): List<CycleDay> = store.value.values.sortedBy { it.date }

    override suspend fun replaceAll(days: List<CycleDay>) {
        require(days.map { it.date }.toSet().size == days.size) { "duplicate dates" }
        store.value = days.associateBy { it.date }
    }
}
