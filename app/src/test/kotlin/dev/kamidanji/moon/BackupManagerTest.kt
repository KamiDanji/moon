package dev.kamidanji.moon

import dev.kamidanji.moon.backup.BackupFiles
import dev.kamidanji.moon.backup.BackupManager
import dev.kamidanji.moon.core.backup.BackupCodec
import dev.kamidanji.moon.core.backup.BackupLimits
import dev.kamidanji.moon.core.common.ApplyBackupResult
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.BackupPasswordProblem
import dev.kamidanji.moon.core.common.BackupPreview
import dev.kamidanji.moon.core.common.ExportResult
import dev.kamidanji.moon.core.common.ReadBackupResult
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleRepository
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupManagerTest {
    private class FakeFiles : BackupFiles {
        val stored = mutableMapOf<String, ByteArray>()
        val deleted = mutableListOf<String>()
        var failWrite = false
        var failRead = false
        var securityOnRead = false
        var corruptOnWrite = false
        var overrideRead: ByteArray? = null
        override fun read(location: BackupLocation, maxBytes: Int): ByteArray {
            if (securityOnRead) throw SecurityException("revoked")
            if (failRead) throw IOException("read")
            overrideRead?.let { return it }
            return (stored[location.value] ?: throw IOException("missing")).let { if (it.size > maxBytes + 1) it.copyOf(maxBytes + 1) else it }
        }
        override fun write(location: BackupLocation, bytes: ByteArray) {
            if (failWrite) throw IOException("write")
            stored[location.value] = if (corruptOnWrite) bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() } else bytes
        }
        override fun deleteQuietly(location: BackupLocation) { deleted += location.value; stored.remove(location.value) }
    }

    /** Delegates to a real in-memory repository but can be told to fail like the live one does. */
    private class FlakyRepository(val inner: InMemoryCycleRepository) : CycleRepository by inner {
        var failReplace = false
        var locked = false
        private fun timeout(): TimeoutCancellationException =
            runBlocking { runCatching { withTimeout(1) { delay(1_000) } }.exceptionOrNull() as TimeoutCancellationException }
        override suspend fun allDays(): List<CycleDay> { if (locked) throw timeout(); return inner.allDays() }
        override suspend fun replaceAll(days: List<CycleDay>) {
            if (locked) throw timeout()
            if (failReplace) throw IllegalStateException("db")
            inner.replaceAll(days)
        }
    }

    private val where = BackupLocation("content://test/backup")
    private val password = "correct horse battery".toCharArray()
    private val days = listOf(
        CycleDay(LocalDate.of(2026, 12, 1), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS), setOf(Mood.LOW), "note"),
        CycleDay(LocalDate.of(2026, 12, 2), FlowIntensity.NONE),
        CycleDay(LocalDate.of(2026, 11, 20), FlowIntensity.LIGHT),
    )
    private val files = FakeFiles()
    private val repo = FlakyRepository(InMemoryCycleRepository(days))
    private val clock = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC)
    private val codec = BackupCodec(iterations = 100_000)
    private fun manager(r: CycleRepository = repo) = BackupManager(r, files, codec, clock, Dispatchers.Unconfined)
    private val manager = manager()

    // ---------------------------------------------------------------- small things

    @Test fun theSuggestedFileNameCarriesTodaysDate() {
        assertEquals("moon-backup-2026-12-17.moonbackup", manager.suggestedFileName())
    }

    @Test fun passwordProblemsAreReportedInTheirOwnTerms() {
        assertEquals(BackupPasswordProblem.TooShort, manager.passwordProblem("short".toCharArray()))
        assertEquals(BackupPasswordProblem.TooLong, manager.passwordProblem("ab".repeat(65).toCharArray()))
        assertEquals(BackupPasswordProblem.Repetitive, manager.passwordProblem("a".repeat(12).toCharArray()))
        assertEquals(null, manager.passwordProblem(password))
    }

    // ---------------------------------------------------------------- export

    @Test fun exportWritesAnEncryptedFileThatOpensToTheSameDays() = runBlocking<Unit> {
        assertEquals(ExportResult.Success(3), manager.export(where, password))
        val file = files.stored.getValue(where.value)
        assertFalse("must not contain readable data", String(file, Charsets.ISO_8859_1).contains("2026-12-01"))
        val reopened = (codec.open(file, password) as dev.kamidanji.moon.core.backup.BackupOpenResult.Opened).days
        assertEquals(days.sortedBy { it.date }, reopened)
    }

    @Test fun exportWithNothingLoggedWritesNothing() = runBlocking<Unit> {
        val empty = manager(FlakyRepository(InMemoryCycleRepository()))
        assertEquals(ExportResult.NothingToExport, empty.export(where, password))
        assertTrue(files.stored.isEmpty())
    }

    @Test fun exportRefusesAWeakPasswordBeforeTouchingAnything() = runBlocking<Unit> {
        for ((pw, problem) in listOf("short" to BackupPasswordProblem.TooShort, "aaaaaaaaaaaa" to BackupPasswordProblem.Repetitive)) {
            assertEquals(ExportResult.InvalidPassword(problem), manager.export(where, pw.toCharArray()))
        }
        assertTrue(files.stored.isEmpty()); assertTrue(files.deleted.isEmpty())
    }

    @Test fun aWriteFailureIsReportedAndTheHalfWrittenFileRemoved() = runBlocking<Unit> {
        files.failWrite = true
        assertEquals(ExportResult.WriteFailed, manager.export(where, password))
        assertEquals(listOf(where.value), files.deleted)
    }

    @Test fun aFileThatDoesNotReadBackIdenticallyIsNeverReportedAsABackup() = runBlocking<Unit> {
        files.corruptOnWrite = true
        assertEquals(ExportResult.WriteFailed, manager.export(where, password))
        assertEquals(listOf(where.value), files.deleted)
        assertTrue(files.stored.isEmpty())
    }

    @Test fun aReadBackFailureAfterWritingIsAlsoAFailure() = runBlocking<Unit> {
        files.failRead = true
        assertEquals(ExportResult.WriteFailed, manager.export(where, password))
        assertEquals(listOf(where.value), files.deleted)
    }

    @Test fun aRevokedLocationIsAFailureNotACrash() = runBlocking<Unit> {
        files.securityOnRead = true
        assertEquals(ExportResult.WriteFailed, manager.export(where, password))
    }

    @Test fun exportWhileLockedIsUnavailableAndWritesNothing() = runBlocking<Unit> {
        repo.locked = true
        assertEquals(ExportResult.Unavailable, manager.export(where, password))
        assertTrue(files.stored.isEmpty())
    }

    // ---------------------------------------------------------------- read

    private suspend fun exportedTo(m: BackupManager = manager) { assertTrue(m.export(where, password) is ExportResult.Success) }

    @Test fun readingShowsWhatIsInTheBackupAndWhatItWouldReplaceAndChangesNothing() = runBlocking<Unit> {
        exportedTo()
        val other = FlakyRepository(InMemoryCycleRepository(listOf(CycleDay(LocalDate.of(2020, 1, 1), FlowIntensity.LIGHT))))
        val target = manager(other)
        val r = target.readBackup(where, password)
        assertEquals(ReadBackupResult.Ready(BackupPreview(3, LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 2), currentDayCount = 1)), r)
        assertEquals("reading must not change anything", listOf(LocalDate.of(2020, 1, 1)), other.inner.allDays().map { it.date })
    }

    @Test fun aWrongPasswordKeepsNothing() = runBlocking<Unit> {
        exportedTo()
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, manager.readBackup(where, "not the password!".toCharArray()))
        assertEquals(ApplyBackupResult.NothingPending, manager.applyBackup())
    }

    @Test fun aFailedReadForgetsAnEarlierSuccessfulOne() = runBlocking<Unit> {
        exportedTo()
        assertTrue(manager.readBackup(where, password) is ReadBackupResult.Ready)
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, manager.readBackup(where, "not the password!".toCharArray()))
        assertEquals(ApplyBackupResult.NothingPending, manager.applyBackup())
    }

    @Test fun eachKindOfProblemFileHasItsOwnResult() = runBlocking<Unit> {
        exportedTo()
        val good = files.stored.getValue(where.value)
        files.overrideRead = "this is not a backup file at all".toByteArray()
        assertEquals(ReadBackupResult.NotABackup, manager.readBackup(where, password))
        files.overrideRead = good.copyOf().also { it[9] = 2 }
        assertEquals(ReadBackupResult.UnsupportedVersion, manager.readBackup(where, password))
        files.overrideRead = ByteArray(BackupLimits.MAX_FILE_BYTES + 1)
        assertEquals(ReadBackupResult.TooLarge, manager.readBackup(where, password))
        files.overrideRead = good.copyOf().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 1).toByte() }
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, manager.readBackup(where, password))
        files.overrideRead = good.copyOf(30)
        assertEquals(ReadBackupResult.WrongPasswordOrDamaged, manager.readBackup(where, password))
    }

    @Test fun aCorrectlyEncryptedButUnacceptableFileIsInvalidContent() = runBlocking<Unit> {
        val tooLong = CycleDay(LocalDate.of(2026, 1, 1), FlowIntensity.LIGHT, note = "x".repeat(CycleDay.MAX_NOTE_LENGTH + 1))
        files.stored[where.value] = codec.encrypt(listOf(tooLong), password)
        assertEquals(ReadBackupResult.InvalidContent, manager.readBackup(where, password))
        assertEquals(ApplyBackupResult.NothingPending, manager.applyBackup())
    }

    @Test fun unreadableAndRevokedFilesAreReadFailures() = runBlocking<Unit> {
        files.failRead = true
        assertEquals(ReadBackupResult.ReadFailed, manager.readBackup(where, password))
        files.failRead = false; files.securityOnRead = true
        assertEquals(ReadBackupResult.ReadFailed, manager.readBackup(where, password))
    }

    @Test fun readingWhileLockedIsUnavailable() = runBlocking<Unit> {
        exportedTo()
        repo.locked = true
        assertEquals(ReadBackupResult.Unavailable, manager.readBackup(where, password))
    }

    // ---------------------------------------------------------------- apply

    @Test fun applyingReplacesEverythingWithTheBackup() = runBlocking<Unit> {
        exportedTo()
        val target = FlakyRepository(InMemoryCycleRepository(listOf(CycleDay(LocalDate.of(2020, 1, 1), FlowIntensity.HEAVY, note = "old"))))
        val m = manager(target)
        assertTrue(m.readBackup(where, password) is ReadBackupResult.Ready)
        assertEquals(ApplyBackupResult.Replaced(3), m.applyBackup())
        assertEquals(days.sortedBy { it.date }, target.inner.allDays())
    }

    @Test fun aBackupCanBeAppliedOnlyOnce() = runBlocking<Unit> {
        exportedTo(); manager.readBackup(where, password)
        assertTrue(manager.applyBackup() is ApplyBackupResult.Replaced)
        assertEquals(ApplyBackupResult.NothingPending, manager.applyBackup())
    }

    @Test fun applyingWithoutReadingChangesNothing() = runBlocking<Unit> {
        assertEquals(ApplyBackupResult.NothingPending, manager.applyBackup())
        assertEquals(3, repo.inner.allDays().size)
    }

    @Test fun discardingForgetsTheBackup() = runBlocking<Unit> {
        exportedTo(); manager.readBackup(where, password)
        manager.discardBackup()
        assertEquals(ApplyBackupResult.NothingPending, manager.applyBackup())
        assertEquals(3, repo.inner.allDays().size)
    }

    @Test fun aFailedSaveLeavesTheOldHistoryAndAllowsARetry() = runBlocking<Unit> {
        exportedTo()
        val target = FlakyRepository(InMemoryCycleRepository(listOf(CycleDay(LocalDate.of(2020, 1, 1), FlowIntensity.HEAVY, note = "old"))))
        val m = manager(target)
        m.readBackup(where, password)
        target.failReplace = true
        assertEquals(ApplyBackupResult.SaveFailed, m.applyBackup())
        assertEquals("old", target.inner.allDays().single().note)
        target.failReplace = false
        assertEquals(ApplyBackupResult.Replaced(3), m.applyBackup())
    }

    @Test fun applyingWhileLockedIsUnavailableAndKeepsTheBackupForLater() = runBlocking<Unit> {
        exportedTo()
        val target = FlakyRepository(InMemoryCycleRepository())
        val m = manager(target)
        m.readBackup(where, password)
        target.locked = true
        assertEquals(ApplyBackupResult.Unavailable, m.applyBackup())
        target.locked = false
        assertEquals(ApplyBackupResult.Replaced(3), m.applyBackup())
    }

    @Test fun anEmptyDataSetIsAValidTargetForAnImport() = runBlocking<Unit> {
        exportedTo()
        val target = FlakyRepository(InMemoryCycleRepository())
        val m = manager(target)
        assertEquals(ReadBackupResult.Ready(BackupPreview(3, LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 2), 0)), m.readBackup(where, password))
        assertEquals(ApplyBackupResult.Replaced(3), m.applyBackup())
    }

    @Test fun thePasswordArrayIsNotChangedByAnyOperation() = runBlocking<Unit> {
        val pw = "correct horse battery".toCharArray()
        manager.export(where, pw); manager.readBackup(where, pw)
        assertEquals("correct horse battery", String(pw))
    }
}
