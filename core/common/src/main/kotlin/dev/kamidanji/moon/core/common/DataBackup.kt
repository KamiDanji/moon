package dev.kamidanji.moon.core.common

import java.time.LocalDate

/**
 * Encrypted export and import of the logged days, as the Settings screen may use it.
 *
 * It is implemented in the app module, so a feature never sees files, keys or crypto. Features pick a place with the
 * system file picker and hand over its address as an opaque [BackupLocation].
 *
 * Importing is two steps so nothing changes until the user has seen what will be replaced: [readBackup] decrypts and
 * fully validates a file and keeps the result in memory, then [applyBackup] replaces the history with it in one
 * all-or-nothing step. [discardBackup] forgets what [readBackup] kept.
 *
 * Every operation needs the app to be unlocked. Passwords are owned by the caller, who must zero them afterwards.
 */
interface DataBackup {
    /** A file name to suggest in the "save as" picker, e.g. `moon-backup-2026-12-17.moonbackup`. */
    fun suggestedFileName(): String

    /** Why [password] cannot protect a backup, or null if it can. The rules live in one place, not in the UI. */
    fun passwordProblem(password: CharArray): BackupPasswordProblem?

    /** Encrypts every logged day under [password] and writes it to [location], then checks what was written. */
    suspend fun export(location: BackupLocation, password: CharArray): ExportResult

    /** Opens the backup at [location]. Nothing in the app changes; the contents are kept until applied or discarded. */
    suspend fun readBackup(location: BackupLocation, password: CharArray): ReadBackupResult

    /** Replaces everything in Moon with the backup from [readBackup]. All or nothing. */
    suspend fun applyBackup(): ApplyBackupResult

    /** Forgets a backup that [readBackup] kept. Safe to call at any time. */
    fun discardBackup()

    /**
     * Call just before the system file picker is shown, and [onSystemPickerClosed] when its result arrives (also when
     * it was cancelled). The picker puts Moon in the background; this stops auto-lock from locking the app out of its
     * own export/import for a bounded time (two minutes at most, void after five). It never extends anything else.
     */
    fun onSystemPickerOpened()

    fun onSystemPickerClosed()
}

/** An address chosen with the system file picker. Opaque on purpose: only the app module turns it into a stream. */
@JvmInline
value class BackupLocation(val value: String)

enum class BackupPasswordProblem { TooShort, TooLong, Repetitive }

sealed interface ExportResult {
    data class Success(val dayCount: Int) : ExportResult

    /** Nothing has been logged yet, so there is nothing to back up. No file was written. */
    data object NothingToExport : ExportResult
    data class InvalidPassword(val problem: BackupPasswordProblem) : ExportResult

    /** The file could not be written, or what was written did not read back identically. It was removed if possible. */
    data object WriteFailed : ExportResult

    /** The app is locked or the database is not open. */
    data object Unavailable : ExportResult
}

/** What a backup holds, shown before the user confirms replacing their data. */
data class BackupPreview(
    val dayCount: Int,
    val firstDate: LocalDate?,
    val lastDate: LocalDate?,
    /** How many logged days Moon holds now; these are what an import would replace. */
    val currentDayCount: Int,
)

sealed interface ReadBackupResult {
    data class Ready(val preview: BackupPreview) : ReadBackupResult

    /** Wrong password, or the file was changed or damaged. Deliberately not told apart. */
    data object WrongPasswordOrDamaged : ReadBackupResult
    data object NotABackup : ReadBackupResult
    data object UnsupportedVersion : ReadBackupResult
    data object TooLarge : ReadBackupResult

    /** The password was right, but the contents are not an acceptable set of days. Nothing was kept. */
    data object InvalidContent : ReadBackupResult
    data object ReadFailed : ReadBackupResult
    data object Unavailable : ReadBackupResult
}

sealed interface ApplyBackupResult {
    data class Replaced(val dayCount: Int) : ApplyBackupResult

    /** [DataBackup.readBackup] was not called, or its result was discarded. */
    data object NothingPending : ApplyBackupResult

    /** The database refused the change. Nothing was changed. */
    data object SaveFailed : ApplyBackupResult
    data object Unavailable : ApplyBackupResult
}
