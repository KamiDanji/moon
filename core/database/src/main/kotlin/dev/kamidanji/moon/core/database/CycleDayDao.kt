package dev.kamidanji.moon.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CycleDayDao {
    @Upsert
    suspend fun upsert(entity: CycleDayEntity)

    @Query("DELETE FROM cycle_day WHERE date = :date")
    suspend fun delete(date: String)

    @Query("SELECT * FROM cycle_day WHERE date = :date")
    fun observeDay(date: String): Flow<CycleDayEntity?>

    /** Inclusive on both ends. ISO dates sort chronologically as text. */
    @Query("SELECT * FROM cycle_day WHERE date BETWEEN :from AND :to ORDER BY date")
    fun observeRange(from: String, to: String): Flow<List<CycleDayEntity>>

    /** Every flow day in the whole history (anything but `none`), oldest first. Periods are derived from these. */
    @Query("SELECT * FROM cycle_day WHERE flow != 'none' ORDER BY date")
    fun observeFlowDays(): Flow<List<CycleDayEntity>>

    @Query("SELECT * FROM cycle_day ORDER BY date")
    suspend fun getAll(): List<CycleDayEntity>
}
