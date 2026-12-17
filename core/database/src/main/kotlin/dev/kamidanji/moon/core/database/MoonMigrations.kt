package dev.kamidanji.moon.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Registry of schema migrations. Every schema bump must add an explicit [Migration] here and a
 * migration test. Destructive migration is deliberately never enabled.
 */
object MoonMigrations {

    /**
     * 1 -> 2: introduces the real `cycle_day` table and drops the `dev_probe` table, which only ever held
     * temporary test scaffolding rows (no user data). The statement below must match the exported schema
     * `schemas/.../2.json`; `MigrationTest` checks that with Room's own validator.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `cycle_day` (`date` TEXT NOT NULL, `flow` TEXT NOT NULL, " +
                    "`symptoms` TEXT NOT NULL, `moods` TEXT NOT NULL, `note` TEXT NOT NULL, PRIMARY KEY(`date`))",
            )
            db.execSQL("DROP TABLE IF EXISTS `dev_probe`")
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
