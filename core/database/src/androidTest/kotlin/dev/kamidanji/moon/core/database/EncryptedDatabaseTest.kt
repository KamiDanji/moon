package dev.kamidanji.moon.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import dev.kamidanji.moon.core.common.DatabaseKeyProvider
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EncryptedDatabaseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "moon-test-${System.nanoTime()}.db"
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val provider = DatabaseKeyProvider { key.copyOf() }

    @Before fun setUp() = cleanUp()
    @After fun tearDown() = cleanUp()

    private fun cleanUp() {
        context.deleteDatabase(name)
    }

    private fun dbFile(): File = context.getDatabasePath(name)

    private fun open() = MoonDatabaseFactory.create(context, provider, name)

    @Test
    fun databaseInitialisesAndAcceptsData() = runBlocking<Unit> {
        val db = open()
        try {
            val id = db.devProbeDao().insert(DevProbeEntity(label = "hello", createdEpochDay = 1))
            assertTrue(id > 0)
            assertEquals(listOf("hello"), db.devProbeDao().getAll().map { it.label })
        } finally {
            db.close()
        }
    }

    @Test
    fun dataPersistsAcrossReopen() = runBlocking<Unit> {
        open().also {
            it.devProbeDao().insert(DevProbeEntity(label = "persisted", createdEpochDay = 2))
            it.close()
        }
        val reopened = open()
        try {
            assertEquals(listOf("persisted"), reopened.devProbeDao().getAll().map { it.label })
        } finally {
            reopened.close()
        }
    }

    @Test
    fun fileIsNotPlainSqliteAndCannotBeOpenedWithOrdinarySqlite() = runBlocking<Unit> {
        open().also {
            it.devProbeDao().insert(DevProbeEntity(label = "secret-marker-9f3a", createdEpochDay = 3))
            it.close()
        }
        val file = dbFile()
        assertTrue("database file should exist", file.exists())

        // 1. An unencrypted SQLite file starts with this 16-byte header. An encrypted one must not.
        val header = file.inputStream().use { s -> ByteArray(16).also { s.read(it) } }
        assertFalse("file has a plaintext SQLite header", String(header, Charsets.ISO_8859_1).startsWith("SQLite format 3"))

        // 2. The stored text must not appear anywhere in the raw file bytes.
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse("plaintext found in database file", raw.contains("secret-marker-9f3a"))

        // 3. The platform SQLite engine must refuse to read it.
        assertThrows(SQLiteException::class.java) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { plain ->
                plain.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() }
            }
        }
    }

    @Test
    fun wrongKeyCannotReadData() = runBlocking<Unit> {
        open().also {
            it.devProbeDao().insert(DevProbeEntity(label = "x", createdEpochDay = 4))
            it.close()
        }
        val wrong = DatabaseKeyProvider { ByteArray(32) { 7 } }
        val db = MoonDatabaseFactory.create(context, wrong, name)
        try {
            assertThrows(Exception::class.java) { runBlocking { db.devProbeDao().getAll() } }
        } finally {
            runCatching { db.close() }
        }
    }

    @Test
    fun keyArrayIsWipedWhenTheDatabaseIsClosedAndItStaysUsableUntilThen() = runBlocking<Unit> {
        val handedOut = mutableListOf<ByteArray>()
        val capturing = DatabaseKeyProvider { key.copyOf().also { handedOut += it } }
        val db = MoonDatabaseFactory.create(context, capturing, name)
        db.devProbeDao().insert(DevProbeEntity(label = "a", createdEpochDay = 1))
        assertEquals(1, handedOut.size)
        // SQLCipher re-keys every new pooled connection from this array, so it must stay intact while open:
        // hammer the database from several threads (forcing extra connections) and require every read to work.
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val threads = List(8) {
            Thread { repeat(20) { try { runBlocking { db.devProbeDao().getAll() } } catch (e: Throwable) { failures.incrementAndGet() } } }
        }
        threads.forEach(Thread::start); threads.forEach(Thread::join)
        assertEquals("concurrent reads must keep working while the database is open", 0, failures.get())
        assertFalse("key array must stay intact while the database is open", handedOut.single().all { it == 0.toByte() })

        db.close()
        assertTrue("key material must be zeroed once the database is closed", handedOut.single().all { it == 0.toByte() })
    }

    /**
     * Control: proves the checks above can actually fail. A deliberately unencrypted Room database
     * (test-only; production code cannot do this, see verifyNoPlaintextDatabase) must be detected as
     * plain SQLite and be readable with ordinary SQLite.
     */
    @Test
    fun controlPlainDatabaseIsDetectedAsPlainSqlite() = runBlocking<Unit> {
        val plainName = "$name.plain"
        try {
            val plain = androidx.room.Room.databaseBuilder(context, MoonDatabase::class.java, plainName).build()
            plain.devProbeDao().insert(DevProbeEntity(label = "secret-marker-9f3a", createdEpochDay = 5))
            plain.close()
            val file = context.getDatabasePath(plainName)
            val header = file.inputStream().use { s -> ByteArray(16).also { s.read(it) } }
            assertTrue(String(header, Charsets.ISO_8859_1).startsWith("SQLite format 3"))
            assertTrue(String(file.readBytes(), Charsets.ISO_8859_1).contains("secret-marker-9f3a"))
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT count(*) FROM dev_probe", null).use { c ->
                    assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0))
                }
            }
        } finally {
            context.deleteDatabase(plainName)
        }
    }
}
