package dev.kamidanji.moon.backup

import dev.kamidanji.moon.core.backup.BackupCodec
import dev.kamidanji.moon.core.backup.BackupOpenResult
import dev.kamidanji.moon.core.backup.BackupPassword
import dev.kamidanji.moon.core.common.ApplyBackupResult
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.BackupPasswordProblem
import dev.kamidanji.moon.core.common.BackupPreview
import dev.kamidanji.moon.core.common.DataBackup
import dev.kamidanji.moon.core.common.ExportResult
import dev.kamidanji.moon.core.common.ReadBackupResult
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleRepository
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [DataBackup] over the cycle repository, the backup codec and a file layer.
 *
 * One operation runs at a time. Key stretching and file access happen off the main thread. A backup that was read
 * stays only in memory, in [pending], until it is applied or discarded; it is never written anywhere in the clear.
 */
class BackupManager(
    private val repository: CycleRepository,
    private val files: BackupFiles,
    private val codec: BackupCodec = BackupCodec(),
    private val clock: Clock = Clock.systemDefaultZone(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pickerOpened: () -> Unit = {},
    private val pickerClosed: () -> Unit = {},
) : DataBackup {
    private val mutex = Mutex()

    @Volatile private var pending: List<CycleDay>? = null

    override fun suggestedFileName(): String = "moon-backup-${LocalDate.now(clock)}.moonbackup"

    override fun passwordProblem(password: CharArray): BackupPasswordProblem? = when (BackupPassword.validate(password)) {
        null -> null
        BackupPassword.Problem.TooShort -> BackupPasswordProblem.TooShort
        BackupPassword.Problem.TooLong -> BackupPasswordProblem.TooLong
        BackupPassword.Problem.Repetitive -> BackupPasswordProblem.Repetitive
    }

    override suspend fun export(location: BackupLocation, password: CharArray): ExportResult = mutex.withLock {
        passwordProblem(password)?.let { return ExportResult.InvalidPassword(it) }
        val days = try {
            repository.allDays()
        } catch (_: TimeoutCancellationException) {
            return ExportResult.Unavailable
        }
        if (days.isEmpty()) return ExportResult.NothingToExport
        withContext(io) {
            try {
                val file = codec.encrypt(days, password)
                files.write(location, file)
                // A backup that cannot be read back is worse than none: check it before reporting success.
                val back = files.read(location, file.size)
                if (!back.contentEquals(file)) {
                    files.deleteQuietly(location)
                    return@withContext ExportResult.WriteFailed
                }
                ExportResult.Success(days.size)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                files.deleteQuietly(location)
                ExportResult.WriteFailed
            } catch (_: SecurityException) {
                ExportResult.WriteFailed
            }
        }
    }

    override suspend fun readBackup(location: BackupLocation, password: CharArray): ReadBackupResult = mutex.withLock {
        pending = null
        val current = try {
            repository.allDays().size
        } catch (_: TimeoutCancellationException) {
            return ReadBackupResult.Unavailable
        }
        withContext(io) {
            val bytes = try {
                files.read(location, dev.kamidanji.moon.core.backup.BackupLimits.MAX_FILE_BYTES)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                return@withContext ReadBackupResult.ReadFailed
            } catch (_: SecurityException) {
                return@withContext ReadBackupResult.ReadFailed
            }
            when (val r = codec.open(bytes, password)) {
                is BackupOpenResult.Opened -> {
                    pending = r.days
                    val dates = r.days.map { it.date }
                    ReadBackupResult.Ready(BackupPreview(r.days.size, dates.minOrNull(), dates.maxOrNull(), current))
                }
                BackupOpenResult.WrongPasswordOrDamaged, BackupOpenResult.Damaged -> ReadBackupResult.WrongPasswordOrDamaged
                BackupOpenResult.NotABackup -> ReadBackupResult.NotABackup
                is BackupOpenResult.UnsupportedVersion -> ReadBackupResult.UnsupportedVersion
                BackupOpenResult.TooLarge -> ReadBackupResult.TooLarge
                is BackupOpenResult.InvalidContent -> ReadBackupResult.InvalidContent
            }
        }
    }

    override suspend fun applyBackup(): ApplyBackupResult = mutex.withLock {
        val days = pending ?: return ApplyBackupResult.NothingPending
        try {
            repository.replaceAll(days)
        } catch (_: TimeoutCancellationException) {
            return ApplyBackupResult.Unavailable
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return ApplyBackupResult.SaveFailed // Room rolled the transaction back: the old history is intact
        }
        pending = null
        ApplyBackupResult.Replaced(days.size)
    }

    override fun discardBackup() {
        pending = null
    }

    override fun onSystemPickerOpened() = pickerOpened()

    override fun onSystemPickerClosed() = pickerClosed()
}
