package dev.kamidanji.moon

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.database.CycleDayEntity
import dev.kamidanji.moon.core.security.AutoLockTimeout
import dev.kamidanji.moon.core.security.LockState
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.RecoveryReason
import dev.kamidanji.moon.core.security.ResetResult
import dev.kamidanji.moon.core.security.SecurityConfig
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end: real [AppContainer], real Keystore, real SQLCipher database, one isolated key set per test.
 * "Restart" means a second AppContainer over the same files with nothing carried over in memory.
 */
class SecureDatabaseLifecycleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val id = "apptest.${System.nanoTime()}"
    private val storeDir = File(context.noBackupFilesDir, "moon-security-$id")
    private val dbName = "moon-$id.db"
    private val config = SecurityConfig(keyPrefix = id, storeDirectory = storeDir)
    private val scopes = mutableListOf<CoroutineScope>()

    private val goodPin = "481516".toCharArray()
    private val wrongPin = "135792".toCharArray()

    @After fun cleanUp() {
        scopes.forEach { it.cancel() }
        context.deleteDatabase(dbName)
        storeDir.deleteRecursively()
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        listOf("pin.wrap", "pin.pepper", "bio.wrap").forEach { ks.deleteEntry("$id.$it.v1") }
    }

    /** A fresh "process": new container, initialised, nothing in memory from before. */
    private fun startProcess(): AppContainer = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        AppContainer(context, config, dbName, scope).also { it.initialize() }
    }

    private fun <T : Any> await(flow: StateFlow<T?>): T = runBlocking { withTimeout(15_000) { flow.filterNotNull().first() } }
    /** The database flow turns null before the close finishes; wait until the WAL is checkpointed and the file stops changing. */
    private fun awaitClosed(app: AppContainer) {
        runBlocking { withTimeout(15_000) { app.database.first { it == null } } }
        val wal = File(dbFile().path + "-wal")
        var last = -1L
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val size = if (dbFile().exists()) dbFile().length() else -1L
            if (!wal.exists() && size == last) return
            last = size
            Thread.sleep(250)
        }
        throw AssertionError("database file never became quiescent")
    }
    private fun dbFile() = context.getDatabasePath(dbName)

    private fun assertNotPlainSqlite() {
        val file = dbFile()
        val header = file.inputStream().use { s -> ByteArray(16).also { s.read(it) } }
        assertFalse("database file must not have a plaintext SQLite header", String(header, Charsets.ISO_8859_1).startsWith("SQLite format 3"))
        assertThrows(SQLiteException::class.java) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.rawQuery("SELECT count(*) FROM sqlite_master", null).use { c -> c.moveToFirst() } }
        }
    }

    private suspend fun insert(app: AppContainer, label: String) =
        await(app.database).cycleDayDao().upsert(CycleDayEntity(date = label, flow = "light", symptoms = "", moods = "", note = "n-$label"))

    private suspend fun labels(app: AppContainer) = await(app.database).cycleDayDao().getAll().map { it.date }

    @Test fun firstRunHasNoDatabaseUntilSetupThenInitialisesAnEncryptedOne() = runBlocking<Unit> {
        val app = startProcess()
        assertEquals(SecurityState.Uninitialized, app.keyManager.state.value)
        assertNull(app.database.value)
        assertFalse(dbFile().exists())

        assertEquals(ProvisionResult.Success, app.keyManager.provision(goodPin.copyOf()))
        await(app.database) // coordinator opened it
        insert(app, "hello")
        assertTrue(dbFile().exists())
        app.keyManager.lock()
        awaitClosed(app)
        assertNotPlainSqlite()
    }

    @Test fun lockingClosesTheDatabaseAndTheKeyIsGone() = runBlocking<Unit> {
        val app = startProcess()
        app.keyManager.provision(goodPin.copyOf()); await(app.database)
        app.keyManager.lock()
        awaitClosed(app)
        assertEquals(LockState.Locked, app.lockState.state.value)
        assertThrows(DatabaseLockedException::class.java) { app.keyManager.getDatabaseKey() }
    }

    @Test fun aWrongPinNeverOpensTheDatabaseAndTheCorrectPinDoes() = runBlocking<Unit> {
        val app = startProcess()
        app.keyManager.provision(goodPin.copyOf()); insert(app, "kept")
        app.keyManager.lock(); awaitClosed(app)

        assertTrue(app.keyManager.unlockWithPin(wrongPin.copyOf()) is UnlockResult.Incorrect)
        Thread.sleep(500) // give the coordinator time to (wrongly) open it
        assertNull(app.database.value)
        assertNotPlainSqlite()

        assertEquals(UnlockResult.Success, app.keyManager.unlockWithPin(goodPin.copyOf()))
        assertEquals(listOf("kept"), labels(app))
    }

    @Test fun restartingTheAppKeepsDataAndAccessThroughThePin() = runBlocking<Unit> {
        val first = startProcess()
        first.keyManager.provision(goodPin.copyOf()); insert(first, "survives restart")
        first.keyManager.lock(); awaitClosed(first)
        scopes.forEach { it.cancel() } // the first process is gone

        val second = startProcess()
        assertEquals(SecurityState.Locked, second.keyManager.state.value)
        assertNull(second.database.value)
        assertThrows(DatabaseLockedException::class.java) { second.keyManager.getDatabaseKey() }
        assertTrue(second.keyManager.unlockWithPin(wrongPin.copyOf()) is UnlockResult.Incorrect)
        assertNull(second.database.value)
        assertEquals(UnlockResult.Success, second.keyManager.unlockWithPin(goodPin.copyOf()))
        assertEquals(listOf("survives restart"), labels(second))
    }

    @Test fun killingTheProcessWhileUnlockedDoesNotLeaveItUnlocked() = runBlocking<Unit> {
        val first = startProcess()
        first.keyManager.provision(goodPin.copyOf()); insert(first, "x")
        // No lock(), no close(): the process just disappears while unlocked.
        scopes.forEach { it.cancel() }
        val second = startProcess()
        assertEquals(SecurityState.Locked, second.keyManager.state.value)
        assertEquals(LockState.Locked, second.lockState.state.value)
        assertNull(second.database.value)
    }

    @Test fun changingThePinKeepsTheDataReadable() = runBlocking<Unit> {
        val app = startProcess()
        app.keyManager.provision(goodPin.copyOf()); insert(app, "before change")
        assertEquals(dev.kamidanji.moon.core.security.PinChangeResult.Success, app.keyManager.changePin(goodPin.copyOf(), "908172".toCharArray()))
        app.keyManager.lock(); awaitClosed(app)
        assertTrue(app.keyManager.unlockWithPin(goodPin.copyOf()) is UnlockResult.Incorrect)
        assertEquals(UnlockResult.Success, app.keyManager.unlockWithPin("908172".toCharArray()))
        assertEquals(listOf("before change"), labels(app))
    }

    @Test fun autoLockImmediatelyClosesTheDatabaseWhenTheAppIsBackgrounded() = runBlocking<Unit> {
        val app = startProcess()
        app.autoLockSettings.set(AutoLockTimeout.Immediately)
        app.keyManager.provision(goodPin.copyOf()); await(app.database)
        app.onAppBackgrounded()
        awaitClosed(app)
        assertEquals(SecurityState.Locked, app.keyManager.state.value)
    }

    @Test fun autoLockSettingPersistsAndDefaultsToOneMinute() {
        val app = startProcess()
        assertEquals(AutoLockTimeout.OneMinute, app.autoLockSettings.get())
        app.autoLockSettings.set(AutoLockTimeout.Immediately)
        assertEquals(AutoLockTimeout.Immediately, startProcess().autoLockSettings.get())
    }

    // ---------------------------------------------------------------- failure and recovery

    @Test fun aLostKeyMeansRecoveryAndTheExistingDatabaseFileIsLeftUntouched() = runBlocking<Unit> {
        val first = startProcess()
        first.keyManager.provision(goodPin.copyOf()); insert(first, "precious")
        first.keyManager.lock(); awaitClosed(first)
        val before = dbFile().readBytes()
        scopes.forEach { it.cancel() }

        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("$id.pin.wrap.v1") // e.g. Keystore wiped

        val second = startProcess()
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.KeysLost), second.keyManager.state.value)
        assertEquals(UnlockResult.RecoveryRequired(RecoveryReason.KeysLost), second.keyManager.unlockWithPin(goodPin.copyOf()))
        assertEquals(ProvisionResult.NotAvailable, second.keyManager.provision(goodPin.copyOf()))
        Thread.sleep(500)
        assertNull(second.database.value)
        assertArrayEquals("the encrypted file must not be modified, replaced or deleted", before, dbFile().readBytes())
    }

    @Test fun eraseAndResetDestroysTheDatabaseAndStartsOverWithAnEmptyOne() = runBlocking<Unit> {
        val first = startProcess()
        first.keyManager.provision(goodPin.copyOf()); insert(first, "old secret")
        first.keyManager.lock(); awaitClosed(first)
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("$id.pin.wrap.v1")
        scopes.forEach { it.cancel() }

        val app = startProcess()
        assertTrue(app.keyManager.state.value is SecurityState.RecoveryRequired)
        assertEquals(ResetResult.Success, app.keyManager.eraseAndReset())
        assertFalse("database file must be deleted", dbFile().exists())
        assertEquals(SecurityState.Uninitialized, app.keyManager.state.value)

        assertEquals(ProvisionResult.Success, app.keyManager.provision("908172".toCharArray()))
        assertEquals("fresh database must not contain old data", emptyList<String>(), labels(app))
    }

    @Test fun aDatabaseThatCannotBeOpenedFailsClosedAndIsNeverReplacedOrReadAsPlaintext() = runBlocking<Unit> {
        val first = startProcess()
        first.keyManager.provision(goodPin.copyOf()); insert(first, "x")
        first.keyManager.lock(); awaitClosed(first)
        scopes.forEach { it.cancel() }
        val garbage = ByteArray(8192).also { java.util.Random(1).nextBytes(it) }
        dbFile().writeBytes(garbage) // wrong or damaged database file

        val second = startProcess()
        assertEquals(UnlockResult.Success, second.keyManager.unlockWithPin(goodPin.copyOf()))
        runBlocking { withTimeout(15_000) { second.databaseOpenFailed.first { it } } }
        runBlocking { withTimeout(15_000) { second.keyManager.state.first { it == SecurityState.Locked } } } // locked again
        assertNull(second.database.value)
        assertArrayEquals("must not overwrite the damaged file", garbage, dbFile().readBytes())
        assertThrows(DatabaseLockedException::class.java) { second.keyManager.getDatabaseKey() }
    }

    @Test fun theMergedAppNeverOpensAPlainDatabaseAtAnyPoint() = runBlocking<Unit> {
        val app = startProcess()
        app.keyManager.provision(goodPin.copyOf()); insert(app, "marker-7c2e")
        app.keyManager.lock(); awaitClosed(app)
        val raw = String(dbFile().readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("marker-7c2e"))
        listOf("", "-wal", "-journal", "-shm").map { File(dbFile().path + it) }.filter { it.exists() }.forEach {
            assertFalse(it.name, String(it.readBytes(), Charsets.ISO_8859_1).contains("marker-7c2e"))
        }
        assertNotNull(app.keyManager)
    }
}
