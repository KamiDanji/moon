package dev.kamidanji.moon

import android.net.Uri
import android.util.Log
import dev.kamidanji.moon.core.backup.BackupCodec
import dev.kamidanji.moon.core.backup.BackupOpenResult
import dev.kamidanji.moon.core.common.ApplyBackupResult
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.ExportResult
import dev.kamidanji.moon.core.common.ReadBackupResult
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.LogDayResult
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.io.File
import java.time.LocalDate
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Export and import end to end: real encrypted database, real ContentResolver file access, real key stretching. */
class BackupAndroidTest {
    private val env = TestContainer()
    private val backup get() = env.container.dataBackup
    private val repo get() = env.container.cycleRepository
    private val password = "correct horse battery".toCharArray()
    private val dir = File(env.context.cacheDir, "backup-test-${System.nanoTime()}")
    private fun location(name: String = "a.moonbackup") = BackupLocation(Uri.fromFile(File(dir, name)).toString())
    private fun file(name: String = "a.moonbackup") = File(dir, name)

    private val days = listOf(
        CycleDay(LocalDate.of(2026, 3, 1), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS, Symptom.BACK_PAIN), setOf(Mood.LOW), "Rested; tea. \u00e9\u00fc \uD83D\uDE00"),
        CycleDay(LocalDate.of(2026, 3, 2), FlowIntensity.NONE),
        CycleDay(LocalDate.of(2026, 2, 3), FlowIntensity.SPOTTING, moods = setOf(Mood.CALM)),
    ).sortedBy { it.date }

    @Before fun setUp() {
        dir.mkdirs()
        env.provision()
        runBlocking {
            // The database opens a moment after the unlock; writes wait for it.
            days.forEach { assertEquals(LogDayResult.Saved, env.container.cycleUseCases.logDay(it)) }
        }
    }

    @After fun tearDown() { dir.deleteRecursively(); env.cleanUp() }

    @Test fun exportThenWipeThenImportRestoresEverythingExactly() = runBlocking<Unit> {
        assertEquals(ExportResult.Success(3), backup.export(location(), password))
        assertTrue(file().length() > 100)
        repo.replaceAll(emptyList())
        assertEquals(0, repo.allDays().size)

        val read = backup.readBackup(location(), password) as ReadBackupResult.Ready
        assertEquals(3, read.preview.dayCount); assertEquals(0, read.preview.currentDayCount)
        assertEquals(ApplyBackupResult.Replaced(3), backup.applyBackup())
        assertEquals(days, repo.allDays())
    }

    @Test fun theFileOnDiskHoldsNoReadableData() = runBlocking<Unit> {
        backup.export(location(), password)
        val text = String(file().readBytes(), Charsets.ISO_8859_1)
        for (needle in listOf("2026-03-01", "cramps", "heavy", "Rested", "tea")) assertFalse("found '$needle'", text.contains(needle))
    }

    @Test fun importReplacesWhatIsThereNowRatherThanMerging() = runBlocking<Unit> {
        backup.export(location(), password)
        repo.upsert(CycleDay(LocalDate.of(2025, 1, 1), FlowIntensity.LIGHT, note = "added later"))
        assertEquals(4, repo.allDays().size)
        backup.readBackup(location(), password); backup.applyBackup()
        assertEquals(days, repo.allDays())
    }

    @Test fun aWrongPasswordChangesNothing() = runBlocking<Unit> {
        backup.export(location(), password)
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, backup.readBackup(location(), "not the password!".toCharArray()))
        assertEquals(ApplyBackupResult.NothingPending, backup.applyBackup())
        assertEquals(days, repo.allDays())
    }

    @Test fun aBackupThatWasTamperedWithOnDiskIsRefused() = runBlocking<Unit> {
        backup.export(location(), password)
        val bytes = file().readBytes(); bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte(); file().writeBytes(bytes)
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, backup.readBackup(location(), password))
        assertEquals(days, repo.allDays())
    }

    @Test fun aTruncatedFileAndAForeignFileAreRefused() = runBlocking<Unit> {
        backup.export(location(), password)
        file("cut.moonbackup").writeBytes(file().readBytes().copyOf(120))
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, backup.readBackup(location("cut.moonbackup"), password))
        file("other.txt").writeText("just a text file, nothing to see here")
        assertEquals(ReadBackupResult.NotABackup, backup.readBackup(location("other.txt"), password))
        assertEquals(ReadBackupResult.ReadFailed, backup.readBackup(location("missing.moonbackup"), password))
    }

    @Test fun exportingOverALongerExistingFileLeavesNoTailBehind() = runBlocking<Unit> {
        file().writeBytes(ByteArray(200_000) { 9 })
        assertEquals(ExportResult.Success(3), backup.export(location(), password))
        assertTrue("the old file must have been truncated, was ${file().length()}", file().length() < 10_000)
        assertTrue(backup.readBackup(location(), password) is ReadBackupResult.Ready)
    }

    @Test fun exportingToAnUnwritableLocationFailsCleanly() = runBlocking<Unit> {
        assertEquals(ExportResult.WriteFailed, backup.export(location("no-such-dir/x.moonbackup"), password))
        assertEquals(days, repo.allDays())
    }

    @Test fun aWeakPasswordWritesNothing() = runBlocking<Unit> {
        assertTrue(backup.export(location(), "short".toCharArray()) is ExportResult.InvalidPassword)
        assertFalse(file().exists())
    }

    @Test fun exportingWithNothingLoggedWritesNothing() = runBlocking<Unit> {
        repo.replaceAll(emptyList())
        assertEquals(ExportResult.NothingToExport, backup.export(location(), password))
        assertFalse(file().exists())
    }

    @Test fun aBackupMadeByTheJvmImplementationOpensOnAndroid() = runBlocking<Unit> {
        val bytes = Base64.getDecoder().decode(BackupFixtureV1.BASE64)
        file("jvm.moonbackup").writeBytes(bytes)
        repo.replaceAll(emptyList())
        val read = backup.readBackup(location("jvm.moonbackup"), BackupFixtureV1.PASSWORD.toCharArray())
        assertTrue("got $read", read is ReadBackupResult.Ready)
        assertEquals(ApplyBackupResult.Replaced(3), backup.applyBackup())
        assertEquals(BackupFixtureV1.days, repo.allDays())
    }

    @Test fun theKeyDerivationAndCipherAgreeWithTheJvmOnTheSameBytes() {
        val codec = BackupCodec()
        val r = codec.open(Base64.getDecoder().decode(BackupFixtureV1.BASE64), BackupFixtureV1.PASSWORD.toCharArray())
        assertEquals(BackupFixtureV1.days, (r as BackupOpenResult.Opened).days)
    }

    @Test fun anAccentedPasswordTypedDecomposedOpensTheFileMadeWithTheComposedForm() = runBlocking<Unit> {
        val composed = "p\u00e4ssw\u00f6rd-\u00fcn\u00efcode".toCharArray()
        val decomposed = "pa\u0308sswo\u0308rd-u\u0308ni\u0308code".toCharArray()
        assertEquals(ExportResult.Success(3), backup.export(location(), composed))
        assertTrue(backup.readBackup(location(), decomposed) is ReadBackupResult.Ready)
    }

    @Test fun realKeyStretchingTimeIsReasonableOnThisDevice() = runBlocking<Unit> {
        val t0 = System.nanoTime()
        backup.export(location(), password)
        val exportMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        backup.readBackup(location(), password)
        val readMs = (System.nanoTime() - t1) / 1_000_000
        Log.i("MOON_TIMING", "export ${exportMs} ms, read ${readMs} ms (600,000 PBKDF2 iterations)")
        assertTrue("export took $exportMs ms", exportMs < 30_000)
        assertTrue("read took $readMs ms", readMs < 30_000)
    }

    @Test fun lockingBlocksEveryOperation() = runBlocking<Unit> {
        backup.export(location(), password)
        env.container.keyManager.lock()
        val db = env.container.database
        kotlinx.coroutines.withTimeout(10_000) { db.let { while (it.value != null) kotlinx.coroutines.delay(50) } }
        assertEquals(ExportResult.Unavailable, backup.export(location("b.moonbackup"), password))
        assertEquals(ReadBackupResult.Unavailable, backup.readBackup(location(), password))
    }
}
