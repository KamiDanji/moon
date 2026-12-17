package dev.kamidanji.moon.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [CycleDayEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class MoonDatabase : RoomDatabase() {
    abstract fun cycleDayDao(): CycleDayDao

    companion object {
        const val NAME = "moon.db"
    }
}
