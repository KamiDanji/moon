package dev.kamidanji.moon.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * DATABASE-TEST SCAFFOLDING. Not a product table and holds no cycle data.
 *
 * Room requires at least one entity, and the encryption/persistence tests in `EncryptedDatabaseTest`
 * need something to write. Remove this entity, [DevProbeDao] and the tests that use them when real
 * domain entities are introduced in Sprint 2. Doing so will need a schema version bump with an
 * explicit migration (or a reset before first release).
 */
@Entity(tableName = "dev_probe")
data class DevProbeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val createdEpochDay: Long,
)
