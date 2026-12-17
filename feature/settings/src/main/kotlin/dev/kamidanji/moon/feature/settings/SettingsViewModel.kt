package dev.kamidanji.moon.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BiometricSupport
import dev.kamidanji.moon.core.common.EnableBiometricResult
import dev.kamidanji.moon.core.common.SecuritySettings
import dev.kamidanji.moon.core.common.SecuritySettingsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch

/** One-off feedback to show after an action. Cleared with [SettingsViewModel.dismissMessage]. */
sealed interface SettingsMessage {
    data class BiometricUnavailable(val support: BiometricSupport) : SettingsMessage
    data object BiometricCancelled : SettingsMessage
    data object BiometricLockedOut : SettingsMessage
    data object BiometricFailed : SettingsMessage
    data object AutoLockNotSaved : SettingsMessage
}

/** What the Settings screen shows. */
data class SettingsUiState(
    val isEmpty: Boolean = true,
    val loaded: Boolean = false,
    val biometricEnabled: Boolean = false,
    val biometricSupport: BiometricSupport = BiometricSupport.Unsupported,
    val autoLock: AutoLockOption = AutoLockOption.OneMinute,
    /** True while an action is running; controls are disabled meanwhile. */
    val busy: Boolean = false,
    val message: SettingsMessage? = null,
)

class SettingsViewModel(private val settings: SecuritySettings) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val message = MutableStateFlow<SettingsMessage?>(null)

    val uiState: StateFlow<SettingsUiState> =
        combine(settings.state, busy, message) { s: SecuritySettingsState, b, m ->
            SettingsUiState(
                loaded = s.loaded, biometricEnabled = s.biometricEnabled, biometricSupport = s.biometricSupport,
                autoLock = s.autoLock, busy = b, message = m,
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, SettingsUiState())

    init {
        refresh()
    }

    /** Re-reads the real state, for example when returning to the screen. */
    fun refresh() {
        viewModelScope.launch { settings.refresh() }
    }

    fun enableBiometric() = run {
        message.value = when (val result = settings.enableBiometric()) {
            EnableBiometricResult.Enabled -> null
            is EnableBiometricResult.Unavailable -> SettingsMessage.BiometricUnavailable(result.support)
            EnableBiometricResult.Cancelled -> SettingsMessage.BiometricCancelled
            EnableBiometricResult.SystemLockout -> SettingsMessage.BiometricLockedOut
            EnableBiometricResult.Failed -> SettingsMessage.BiometricFailed
        }
    }

    fun disableBiometric() = run {
        settings.disableBiometric()
        message.value = null
    }

    fun setAutoLock(option: AutoLockOption) = run {
        message.value = if (settings.setAutoLock(option)) null else SettingsMessage.AutoLockNotSaved
    }

    fun dismissMessage() {
        message.value = null
    }

    /** Runs one action at a time; a second tap while one is running is ignored. */
    private fun run(action: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                action()
            } finally {
                busy.value = false
            }
        }
    }

    companion object {
        fun factory(settings: SecuritySettings) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(settings) as T
        }
    }
}
