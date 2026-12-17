package dev.kamidanji.moon.core.database

import androidx.room.migration.Migration

/**
 * Registry of schema migrations. Every schema bump must add an explicit [Migration] here and a
 * migration test. Destructive migration is deliberately never enabled.
 */
object MoonMigrations {
    val ALL: Array<Migration> = emptyArray()
}
