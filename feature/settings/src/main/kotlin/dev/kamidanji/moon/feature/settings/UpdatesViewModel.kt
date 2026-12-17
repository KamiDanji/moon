package dev.kamidanji.moon.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.core.common.AppUpdates
import dev.kamidanji.moon.core.common.InstallRequest
import dev.kamidanji.moon.core.common.UpdateState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the updates card shows. */
data class UpdatesUiState(
    val currentVersion: String,
    val update: UpdateState = UpdateState.Idle,
    /** True after the user asked to install but Android does not yet allow Moon to install apps. */
    val needsInstallPermission: Boolean = false,
)

/**
 * Drives the updates card. Every step is a button the user pressed; nothing runs on its own. A step that is
 * already running ignores further taps, and leaving the screen cancels a running check or download.
 */
class UpdatesViewModel(private val updates: AppUpdates) : ViewModel() {
    private val _uiState = MutableStateFlow(UpdatesUiState(updates.currentVersion, updates.state.value))
    val uiState: StateFlow<UpdatesUiState> = _uiState.asStateFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch {
            updates.state.collect { s -> _uiState.value = _uiState.value.copy(update = s, needsInstallPermission = _uiState.value.needsInstallPermission && s is UpdateState.Ready) }
        }
    }

    fun check() = launch { updates.check() }

    fun download() = launch { updates.download() }

    fun install() = launch {
        _uiState.value = _uiState.value.copy(needsInstallPermission = false)
        if (updates.install() == InstallRequest.NeedsInstallPermission) {
            _uiState.value = _uiState.value.copy(needsInstallPermission = true)
        }
    }

    /** Stops a running check or download. The update stays available to download again. */
    fun cancel() {
        job?.cancel()
    }

    /** Called when the user returns from the system setting: they can simply press Install again. */
    fun permissionPromptShown() {
        _uiState.value = _uiState.value.copy(needsInstallPermission = false)
    }

    private fun launch(block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = viewModelScope.launch { block() }
    }

    companion object {
        fun factory(updates: AppUpdates) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = UpdatesViewModel(updates) as T
        }
    }
}
