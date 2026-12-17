package dev.kamidanji.moon.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.core.common.ApplyBackupResult
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.BackupPasswordProblem
import dev.kamidanji.moon.core.common.BackupPreview
import dev.kamidanji.moon.core.common.DataBackup
import dev.kamidanji.moon.core.common.ExportResult
import dev.kamidanji.moon.core.common.ReadBackupResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Which page of the backup flow is showing. */
enum class BackupStage {
    Closed,

    /** Export: choose a password, then where to save. */
    ExportForm,

    /** Import: a file was picked; ask for its password. */
    ImportPassword,

    /** Import: the backup was opened and checked; show what it holds and ask before replacing anything. */
    ImportConfirm,

    /** The operation finished; see [BackupUiState.doneKind]. */
    Done,
}

enum class BackupKind { Export, Import }

sealed interface BackupMessage {
    data class WeakPassword(val problem: BackupPasswordProblem) : BackupMessage
    data object NothingToExport : BackupMessage
    data object WriteFailed : BackupMessage
    data object Unavailable : BackupMessage
    data object WrongPasswordOrDamaged : BackupMessage
    data object NotABackup : BackupMessage
    data object UnsupportedVersion : BackupMessage
    data object TooLarge : BackupMessage
    data object InvalidContent : BackupMessage
    data object ReadFailed : BackupMessage
    data object SaveFailed : BackupMessage
    data object NothingPending : BackupMessage
}

/** What the backup pages render. It never carries a password. */
data class BackupUiState(
    val stage: BackupStage = BackupStage.Closed,
    val busy: Boolean = false,
    val message: BackupMessage? = null,
    val preview: BackupPreview? = null,
    val doneKind: BackupKind = BackupKind.Export,
    val doneDayCount: Int = 0,
)

/**
 * Drives export and import. Passwords are never stored here: the screen hands a [CharArray] to each call, and it is
 * zeroed as soon as the call returns. The only thing kept between steps is the opaque location of the file picked for
 * an import.
 */
class BackupViewModel(private val backup: DataBackup) : ViewModel() {
    private val _state = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = _state.asStateFlow()

    /** What is typed in the password boxes. Cleared on every way out; never copied into the UI state. */
    val fields = BackupFields()

    private var importLocation: BackupLocation? = null
    private var cancelWhenDone = false

    /** True from just before the system picker opens until its result arrives. */
    @Volatile var pickerOpen: Boolean = false
        private set

    fun suggestedFileName(): String = backup.suggestedFileName()

    fun passwordProblem(password: CharArray): BackupPasswordProblem? = backup.passwordProblem(password)

    // ---------------------------------------------------------------- the system picker

    fun pickerOpened() {
        pickerOpen = true
        backup.onSystemPickerOpened()
    }

    fun pickerClosed() {
        pickerOpen = false
        backup.onSystemPickerClosed()
    }

    // ---------------------------------------------------------------- navigation

    fun openExport() {
        if (_state.value.busy) return
        cancelWhenDone = false
        fields.clear()
        _state.value = BackupUiState(stage = BackupStage.ExportForm)
    }

    /** A file was picked for import; ask for its password. */
    fun openImport(location: BackupLocation) {
        if (_state.value.busy) return
        cancelWhenDone = false
        backup.discardBackup()
        fields.clear()
        importLocation = location
        _state.value = BackupUiState(stage = BackupStage.ImportPassword)
    }

    /** One step back: from the confirmation to the password, otherwise closes. */
    fun onBack() {
        val s = _state.value
        if (s.busy) return
        if (s.stage == BackupStage.ImportConfirm) {
            backup.discardBackup()
            fields.clear()
            _state.update { it.copy(stage = BackupStage.ImportPassword, message = null, preview = null) }
        } else {
            cancel()
        }
    }

    /** Closes the flow and forgets any backup that was opened. Safe at any time, including when leaving Settings. */
    fun cancel() {
        fields.clear()
        if (_state.value.busy) { cancelWhenDone = true; return }
        backup.discardBackup()
        importLocation = null
        _state.value = BackupUiState()
    }

    fun finish() = cancel()

    /**
     * The app went to the background. Typed passwords and any opened backup are dropped, except while the system file
     * picker is what put the app there: the export password must still be here when the picker returns.
     */
    fun onStopped() {
        if (!pickerOpen) cancel()
    }

    // ---------------------------------------------------------------- export

    /** Encrypts everything under [password] and writes it to [location]. [password] is zeroed before this returns. */
    fun export(location: BackupLocation, password: CharArray) {
        val s = _state.value
        if (s.busy || s.stage != BackupStage.ExportForm) { password.fill('\u0000'); return }
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val result = backup.export(location, password)
                _state.update { it.copy(busy = false) }
                when (result) {
                    is ExportResult.Success -> { fields.clear(); _state.value = BackupUiState(stage = BackupStage.Done, doneKind = BackupKind.Export, doneDayCount = result.dayCount) }
                    ExportResult.NothingToExport -> fail(BackupMessage.NothingToExport)
                    is ExportResult.InvalidPassword -> fail(BackupMessage.WeakPassword(result.problem))
                    ExportResult.WriteFailed -> fail(BackupMessage.WriteFailed)
                    ExportResult.Unavailable -> fail(BackupMessage.Unavailable)
                }
            } finally {
                password.fill('\u0000')
                _state.update { it.copy(busy = false) }
                finishDeferredCancel()
            }
        }
    }

    // ---------------------------------------------------------------- import

    /** Opens the picked backup with [password], keeping it in memory for [confirmReplace]. [password] is zeroed. */
    fun readBackup(password: CharArray) {
        val s = _state.value
        val location = importLocation
        if (s.busy || s.stage != BackupStage.ImportPassword || location == null) { password.fill('\u0000'); return }
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                when (val r = backup.readBackup(location, password)) {
                    is ReadBackupResult.Ready -> { fields.clear(); _state.update { it.copy(stage = BackupStage.ImportConfirm, preview = r.preview, message = null) } }
                    ReadBackupResult.WrongPasswordOrDamaged -> fail(BackupMessage.WrongPasswordOrDamaged)
                    ReadBackupResult.NotABackup -> fail(BackupMessage.NotABackup)
                    ReadBackupResult.UnsupportedVersion -> fail(BackupMessage.UnsupportedVersion)
                    ReadBackupResult.TooLarge -> fail(BackupMessage.TooLarge)
                    ReadBackupResult.InvalidContent -> fail(BackupMessage.InvalidContent)
                    ReadBackupResult.ReadFailed -> fail(BackupMessage.ReadFailed)
                    ReadBackupResult.Unavailable -> fail(BackupMessage.Unavailable)
                }
            } finally {
                password.fill('\u0000')
                _state.update { it.copy(busy = false) }
                finishDeferredCancel()
            }
        }
    }

    /** The user confirmed: replace everything with the backup that was opened. */
    fun confirmReplace() {
        val s = _state.value
        if (s.busy || s.stage != BackupStage.ImportConfirm) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                when (val r = backup.applyBackup()) {
                    is ApplyBackupResult.Replaced -> {
                        importLocation = null
                        fields.clear()
                        _state.value = BackupUiState(stage = BackupStage.Done, doneKind = BackupKind.Import, doneDayCount = r.dayCount)
                    }
                    ApplyBackupResult.SaveFailed -> fail(BackupMessage.SaveFailed)
                    ApplyBackupResult.Unavailable -> fail(BackupMessage.Unavailable)
                    ApplyBackupResult.NothingPending ->
                        _state.update { it.copy(stage = BackupStage.ImportPassword, preview = null, message = BackupMessage.NothingPending) }
                }
            } finally {
                _state.update { it.copy(busy = false) }
                finishDeferredCancel()
            }
        }
    }

    private fun fail(message: BackupMessage) = _state.update { it.copy(message = message) }

    private fun finishDeferredCancel() {
        if (cancelWhenDone) { cancelWhenDone = false; cancel() }
    }

    override fun onCleared() {
        // The in-memory copy of an opened backup must not outlive the screen.
        fields.clear()
        backup.discardBackup()
        pickerOpen = false
        backup.onSystemPickerClosed()
    }

    companion object {
        fun factory(backup: DataBackup) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = BackupViewModel(backup) as T
        }
    }
}
