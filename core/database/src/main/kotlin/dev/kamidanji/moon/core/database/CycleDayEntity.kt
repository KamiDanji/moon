package dev.kamidanji.moon.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One logged day. A row existing means "the day was logged", including a logged no-bleeding day.
 *
 * Plain storage types on purpose: this module does not know the domain model. The `data` module maps.
 *  - [date]: ISO-8601 local date (`2026-03-15`). Text, so it sorts chronologically and survives time-zone changes.
 *  - [flow]: stable flow id (`none`, `spotting`, `light`, `medium`, `heavy`), never a display string.
 *  - [symptoms], [moods]: comma-separated stable ids in sorted order, empty string for none.
 *  - [note]: free text; the most sensitive field. Never log it.
 *
 * Periods are not stored anywhere; they are derived from these rows.
 */
@Entity(tableName = "cycle_day")
data class CycleDayEntity(
    @PrimaryKey val date: String,
    val flow: String,
    val symptoms: String,
    val moods: String,
    val note: String,
)
