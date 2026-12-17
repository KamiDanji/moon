package dev.kamidanji.moon.core.database

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.security.SecureRandom
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Migration tests run against a real SQLCipher database: version 1 is created from the exported
 * `1.json`, filled with data, migrated by the production [MoonMigrations], and validated by Room against
 * the exported `2.json`.
 */
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test-${System.nanoTime()}.db"
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }

    @get:Rule
    val helper: MigrationTestHelper = run {
        System.loadLibrary("sqlcipher")
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            MoonDatabase::class.java,
            emptyList(),
            SupportOpenHelperFactory(key.copyOf()),
        )
    }

    @Before fun setUp() { context.deleteDatabase(name) }
    @After fun tearDown() { context.deleteDatabase(name) }

    private fun SupportSQLiteDatabase.tables(): Set<String> =
        query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    @Test
    fun migratingAPopulatedVersion1DatabaseCreatesTheNewTableAndDropsTheScaffolding() {
        helper.createDatabase(name, 1).use { v1 ->
            assertTrue(v1.tables().contains("dev_probe"))
            v1.execSQL("INSERT INTO dev_probe (label, createdEpochDay) VALUES ('a', 1), ('b', 2), ('c', 3)")
            v1.query("SELECT count(*) FROM dev_probe").use { assertTrue(it.moveToFirst()); assertEquals(3, it.getInt(0)) }
        }

        // runMigrationsAndValidate fails if the migrated schema differs in any way from the exported 2.json.
        helper.runMigrationsAndValidate(name, 2, true, MoonMigrations.MIGRATION_1_2).use { v2 ->
            val tables = v2.tables()
            assertTrue("cycle_day must exist", tables.contains("cycle_day"))
            assertFalse("dev_probe must be dropped", tables.contains("dev_probe"))
            v2.query("SELECT count(*) FROM cycle_day").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test
    fun theNewTableHasTheExpectedColumnsAndPrimaryKey() {
        helper.createDatabase(name, 1).close()
        helper.runMigrationsAndValidate(name, 2, true, MoonMigrations.MIGRATION_1_2).use { v2 ->
            val columns = mutableListOf<Triple<String, String, Pair<Boolean, Int>>>() // name, type, (notNull, pkPosition)
            v2.query("PRAGMA table_info(`cycle_day`)").use { c ->
                while (c.moveToNext()) {
                    columns += Triple(c.getString(c.getColumnIndexOrThrow("name")), c.getString(c.getColumnIndexOrThrow("type")),
                        (c.getInt(c.getColumnIndexOrThrow("notnull")) == 1) to c.getInt(c.getColumnIndexOrThrow("pk")))
                }
            }
            assertEquals(
                listOf(
                    Triple("date", "TEXT", true to 1), Triple("flow", "TEXT", true to 0), Triple("symptoms", "TEXT", true to 0),
                    Triple("moods", "TEXT", true to 0), Triple("note", "TEXT", true to 0),
                ),
                columns,
            )
        }
    }

    @Test
    fun theMigratedDatabaseIsStillEncryptedAndAcceptsRealData() {
        helper.createDatabase(name, 1).close()
        helper.runMigrationsAndValidate(name, 2, true, MoonMigrations.MIGRATION_1_2).use { v2 ->
            v2.execSQL("INSERT INTO cycle_day (date, flow, symptoms, moods, note) VALUES ('2026-03-15', 'none', 'cramps', 'low', 'secret-marker-77c1')")
        }
        val file = context.getDatabasePath(name)
        assertFalse(String(file.inputStream().use { s -> ByteArray(16).also { s.read(it) } }, Charsets.ISO_8859_1).startsWith("SQLite format 3"))
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("secret-marker-77c1"))
    }

    @Test
    fun theProductionOpenPathMigratesAVersion1DatabaseAndKeepsItUsable() {
        helper.createDatabase(name, 1).use { it.execSQL("INSERT INTO dev_probe (label, createdEpochDay) VALUES ('x', 1)") }
        val db = MoonDatabaseFactory.create(context, dev.kamidanji.moon.core.common.DatabaseKeyProvider { key.copyOf() }, name)
        try {
            kotlinx.coroutines.runBlocking {
                db.cycleDayDao().upsert(CycleDayEntity("2026-03-15", "light", "acne", "happy", "after migration"))
                assertEquals(listOf("after migration"), db.cycleDayDao().getAll().map { it.note })
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun destructiveMigrationIsNeverEnabledAndNothingIsSilentlyReset() {
        // A database at version 1 with no registered path to version 2 must fail, not be wiped.
        helper.createDatabase(name, 1).use { it.execSQL("INSERT INTO dev_probe (label, createdEpochDay) VALUES ('keep', 1)") }
        val result = runCatching {
            androidx.room.Room.databaseBuilder(context, MoonDatabase::class.java, name)
                .openHelperFactory(SupportOpenHelperFactory(key.copyOf())) // deliberately without addMigrations
                .build().also { db -> kotlinx.coroutines.runBlocking { db.cycleDayDao().getAll() }; db.close() }
        }
        assertTrue("opening without a migration must fail instead of resetting", result.isFailure)
    }
}
