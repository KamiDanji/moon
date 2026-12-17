package dev.kamidanji.moon.data

import dev.kamidanji.moon.core.database.CycleDayDao
import dev.kamidanji.moon.core.database.CycleDayEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory DAO mirroring the SQL in [CycleDayDao] (text comparison on ISO dates, flow != 'none'). */
class FakeCycleDayDao(initial: List<CycleDayEntity> = emptyList()) : CycleDayDao {
    private val rows = MutableStateFlow(initial.associateBy { it.date })

    override suspend fun upsert(entity: CycleDayEntity) { rows.value = rows.value + (entity.date to entity) }
    override suspend fun delete(date: String) { rows.value = rows.value - date }
    override fun observeDay(date: String): Flow<CycleDayEntity?> = rows.map { it[date] }
    override fun observeRange(from: String, to: String): Flow<List<CycleDayEntity>> =
        rows.map { all -> all.values.filter { it.date >= from && it.date <= to }.sortedBy { it.date } }
    override fun observeFlowDays(): Flow<List<CycleDayEntity>> =
        rows.map { all -> all.values.filter { it.flow != "none" }.sortedBy { it.date } }
    override suspend fun getAll(): List<CycleDayEntity> = rows.value.values.sortedBy { it.date }
    override suspend fun deleteAll() { rows.value = emptyMap() }
    override suspend fun upsertAll(entities: List<CycleDayEntity>) { rows.value = rows.value + entities.associateBy { it.date } }

    /** Mirrors the @Transaction default method: all-or-nothing. [failOnReplace] simulates a failure part-way. */
    var failOnReplace = false
    override suspend fun replaceAll(entities: List<CycleDayEntity>) {
        val before = rows.value
        try {
            deleteAll()
            if (failOnReplace) throw IllegalStateException("simulated failure")
            upsertAll(entities)
        } catch (e: Exception) {
            rows.value = before
            throw e
        }
    }
}
