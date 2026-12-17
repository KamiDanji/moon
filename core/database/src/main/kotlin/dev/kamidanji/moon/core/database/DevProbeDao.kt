package dev.kamidanji.moon.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** DATABASE-TEST SCAFFOLDING, see [DevProbeEntity]. Remove in Sprint 2. */
@Dao
interface DevProbeDao {
    @Insert
    suspend fun insert(entity: DevProbeEntity): Long

    @Query("SELECT * FROM dev_probe ORDER BY id")
    fun observeAll(): Flow<List<DevProbeEntity>>

    @Query("SELECT * FROM dev_probe ORDER BY id")
    suspend fun getAll(): List<DevProbeEntity>

    @Query("DELETE FROM dev_probe")
    suspend fun clear()
}
