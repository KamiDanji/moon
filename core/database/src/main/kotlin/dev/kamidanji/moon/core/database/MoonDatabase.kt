package dev.kamidanji.moon.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [DevProbeEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class MoonDatabase : RoomDatabase() {
    abstract fun devProbeDao(): DevProbeDao

    companion object {
        const val NAME = "moon.db"
    }
}
