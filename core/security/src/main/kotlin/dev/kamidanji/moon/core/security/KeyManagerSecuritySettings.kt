package dev.kamidanji.moon.core.security

import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BiometricSupport
import dev.kamidanji.moon.core.common.EnableBiometricResult
import dev.kamidanji.moon.core.common.SecuritySettings
import dev.kamidanji.moon.core.common.SecuritySettingsState
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [SecuritySettings] on top of the [DatabaseKeyManager] and the stored auto-lock preference.
 *
 * It exposes no PIN operation at all, so Settings cannot weaken or bypass the PIN.
 *
 * @param authorizer supplies a prompt bound to the current screen, or null if there is none (then enabling
 *   biometrics fails without touching anything).
 */
class KeyManagerSecuritySettings(
    private val manager: DatabaseKeyManager,
    private val readAutoLock: () -> AutoLockTimeout,
    private val writeAutoLock: (AutoLockTimeout) -> Unit,
    private val authorizer: () -> BiometricAuthorizer?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SecuritySettings {

    private val _state = MutableStateFlow(SecuritySettingsState())
    override val state: StateFlow<SecuritySettingsState> = _state.asStateFlow()
    private val mutex = Mutex()

    override suspend fun refresh() = mutex.withLock { refreshLocked() }

    override suspend fun enableBiometric(): EnableBiometricResult = mutex.withLock {
        val result = enableLocked()
        refreshLocked()
        result
    }

    override suspend fun disableBiometric() = mutex.withLock {
        manager.disableBiometric() // removes only the biometric key and its wrapped copy; the PIN path is untouched
        refreshLocked()
    }

    override suspend fun setAutoLock(option: AutoLockOption): Boolean = mutex.withLock {
        val saved = try {
            withContext(io) { writeAutoLock(option.toTimeout()) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            false
        }
        refreshLocked()
        saved
    }

    private suspend fun enableLocked(): EnableBiometricResult {
        val status = manager.biometricStatus()
        if (status is BiometricStatus.Enabled) return EnableBiometricResult.Enabled
        val availability = (status as BiometricStatus.NotEnabled).availability
        if (availability != BiometricAvailability.Available) return EnableBiometricResult.Unavailable(availability.toSupport())
        val prompt = authorizer() ?: return EnableBiometricResult.Failed

        val result = when (manager.enableBiometric(prompt)) {
            BiometricEnableResult.Success -> EnableBiometricResult.Enabled
            is BiometricEnableResult.Unavailable -> EnableBiometricResult.Unavailable(availability.toSupport())
            BiometricEnableResult.Cancelled -> EnableBiometricResult.Cancelled
            BiometricEnableResult.SystemLockout -> EnableBiometricResult.SystemLockout
            BiometricEnableResult.NotUnlocked, BiometricEnableResult.Failed -> EnableBiometricResult.Failed
        }
        if (result != EnableBiometricResult.Enabled) return result

        // Do not trust the success code alone: confirm biometric unlock is really configured, or leave it off.
        if (manager.biometricStatus() !is BiometricStatus.Enabled) {
            manager.disableBiometric()
            return EnableBiometricResult.Failed
        }
        return result
    }

    private suspend fun refreshLocked() {
        val status = manager.biometricStatus()
        val timeout = withContext(io) { readAutoLock() }
        _state.value = SecuritySettingsState(
            loaded = true,
            biometricEnabled = status is BiometricStatus.Enabled,
            biometricSupport = when (status) {
                BiometricStatus.Enabled -> BiometricSupport.Available
                is BiometricStatus.NotEnabled -> status.availability.toSupport()
            },
            autoLock = timeout.toOption(),
        )
    }
}

private fun BiometricAvailability.toSupport() = when (this) {
    BiometricAvailability.Available -> BiometricSupport.Available
    BiometricAvailability.NoneEnrolled -> BiometricSupport.NoneEnrolled
    BiometricAvailability.NoHardware -> BiometricSupport.NoHardware
    BiometricAvailability.TemporarilyUnavailable -> BiometricSupport.TemporarilyUnavailable
    BiometricAvailability.Unsupported -> BiometricSupport.Unsupported
}

private fun AutoLockOption.toTimeout() = when (this) {
    AutoLockOption.Immediately -> AutoLockTimeout.Immediately
    AutoLockOption.OneMinute -> AutoLockTimeout.OneMinute
}

private fun AutoLockTimeout.toOption() = when (this) {
    AutoLockTimeout.Immediately -> AutoLockOption.Immediately
    AutoLockTimeout.OneMinute -> AutoLockOption.OneMinute
}
