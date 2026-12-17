package dev.kamidanji.moon.lock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.kamidanji.moon.AppContainer
import dev.kamidanji.moon.core.security.BiometricAuthorizer
import dev.kamidanji.moon.core.security.BiometricAvailability
import dev.kamidanji.moon.core.security.BiometricEnableResult
import dev.kamidanji.moon.core.security.BiometricPinResetResult
import dev.kamidanji.moon.core.security.BiometricStatus
import dev.kamidanji.moon.core.security.BiometricUnlockResult
import dev.kamidanji.moon.core.security.PinProblem
import dev.kamidanji.moon.core.security.PinRules
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.RecoveryReason
import dev.kamidanji.moon.core.security.ResetResult
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import kotlin.math.ceil
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Which full-screen page the lock layer is showing. [Unlocked] means "show the app". */
enum class LockScreen { Loading, Setup, OfferBiometric, Unlock, ForgotPin, Recovery, NewPin, Unlocked }

/** Setting a PIN takes two entries: [Enter] it, then [Confirm] it. */
enum class PinStep { Enter, Confirm }

sealed interface LockMessage {
    data class WeakPin(val problem: PinProblem) : LockMessage
    data object PinsDoNotMatch : LockMessage
    data class IncorrectPin(val attemptsBeforeLockout: Int) : LockMessage
    data object LockedOut : LockMessage
    data object DatabaseCouldNotOpen : LockMessage
    data object GenericError : LockMessage
    data object BiometricsChanged : LockMessage
    data object BiometricFailed : LockMessage
    data object ResetFailed : LockMessage
    data object PinResetFailed : LockMessage
}

/**
 * Everything the lock screens render. It carries the *number* of digits entered, never the digits.
 */
data class LockUiState(
    val screen: LockScreen = LockScreen.Loading,
    val step: PinStep = PinStep.Enter,
    val pinLength: Int = 0,
    val message: LockMessage? = null,
    val busy: Boolean = false,
    val lockoutSeconds: Int = 0,
    val biometricEnabled: Boolean = false,
    val recoveryReason: RecoveryReason? = null,
) {
    val canSubmit: Boolean get() = !busy && lockoutSeconds == 0 && pinLength >= PinRules.MIN_LENGTH
}

/**
 * Drives the lock layer: first-time PIN setup, unlock, forgotten-PIN recovery and erase-and-reset.
 *
 * PIN digits live only in a private [CharArray] that is zeroed after each use and on clear. UI state holds just
 * the length. All security decisions are made by [AppContainer.keyManager]; this class only sequences the screens.
 */
class LockViewModel(private val container: AppContainer) : ViewModel() {
    private val buffer = CharArray(PinRules.MAX_LENGTH)
    private var length = 0
    private var firstEntry: CharArray? = null
    private var tickJob: Job? = null

    private data class Local(
        val step: PinStep = PinStep.Enter,
        val pinLength: Int = 0,
        val message: LockMessage? = null,
        val busy: Boolean = false,
        val lockoutSeconds: Int = 0,
        val forgot: Boolean = false,
        val offerBiometric: Boolean = false,
        val recoveryPending: Boolean = false,
        val biometricEnabled: Boolean = false,
    )

    private val local = MutableStateFlow(Local())
    private val security: Flow<SecurityState?> = flow {
        emit(null)
        container.initialization.await()
        emitAll(container.keyManager.state)
    }

    val uiState: StateFlow<LockUiState> = combine(security, container.databaseOpenFailed, local) { sec, openFailed, l ->
        val screen = when (sec) {
            null -> LockScreen.Loading
            SecurityState.Uninitialized -> LockScreen.Setup
            SecurityState.Unlocked -> when {
                l.recoveryPending -> LockScreen.NewPin
                l.offerBiometric -> LockScreen.OfferBiometric
                else -> LockScreen.Unlocked
            }
            SecurityState.Locked -> if (l.forgot) LockScreen.ForgotPin else LockScreen.Unlock
            is SecurityState.RecoveryRequired -> LockScreen.Recovery
        }
        LockUiState(
            screen = screen,
            step = l.step,
            pinLength = l.pinLength,
            message = l.message ?: if (openFailed && screen == LockScreen.Unlock) LockMessage.DatabaseCouldNotOpen else null,
            busy = l.busy,
            lockoutSeconds = l.lockoutSeconds,
            biometricEnabled = l.biometricEnabled,
            recoveryReason = (sec as? SecurityState.RecoveryRequired)?.reason,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LockUiState())

    init {
        viewModelScope.launch {
            security.filterNotNull().collect { state ->
                if (state != SecurityState.Unlocked) {
                    wipeEntry()
                    local.update { it.copy(step = PinStep.Enter, pinLength = 0, offerBiometric = it.offerBiometric && state == SecurityState.Uninitialized, recoveryPending = false) }
                }
                if (state == SecurityState.Locked) refreshBiometric()
            }
        }
    }

    // ------------------------------------------------------------------ PIN entry

    fun onDigit(digit: Char) {
        val l = local.value
        if (l.busy || l.lockoutSeconds > 0 || length >= buffer.size || digit !in '0'..'9') return
        buffer[length++] = digit
        local.update { it.copy(pinLength = length, message = null) }
    }

    fun onBackspace() {
        if (local.value.busy || length == 0) return
        buffer[--length] = '\u0000'
        local.update { it.copy(pinLength = length, message = null) }
    }

    /** Back from the confirm step to the first entry. */
    fun onRestartEntry() {
        wipeEntry()
        local.update { it.copy(step = PinStep.Enter, pinLength = 0, message = null) }
    }

    /** The main button: Continue / Confirm / Unlock, depending on the screen. */
    fun onSubmit() {
        val state = uiState.value
        if (!state.canSubmit) return
        when (state.screen) {
            LockScreen.Setup, LockScreen.NewPin -> if (state.step == PinStep.Enter) firstEntryDone() else confirmDone(state.screen)
            LockScreen.Unlock -> unlockWithPin()
            else -> Unit
        }
    }

    private fun firstEntryDone() {
        val entry = buffer.copyOf(length)
        val problem = PinRules.validate(entry)
        if (problem != null) {
            entry.fill('\u0000')
            wipeEntry()
            local.update { it.copy(pinLength = 0, message = LockMessage.WeakPin(problem)) }
            return
        }
        firstEntry?.fill('\u0000')
        firstEntry = entry
        wipeBuffer()
        local.update { it.copy(step = PinStep.Confirm, pinLength = 0, message = null) }
    }

    private fun confirmDone(screen: LockScreen) {
        val first = firstEntry
        val second = buffer.copyOf(length)
        if (first == null || !first.contentEquals(second)) {
            second.fill('\u0000')
            first?.fill('\u0000'); firstEntry = null
            wipeBuffer()
            local.update { it.copy(step = PinStep.Enter, pinLength = 0, message = LockMessage.PinsDoNotMatch) }
            return
        }
        second.fill('\u0000')
        firstEntry = null
        wipeBuffer()
        local.update { it.copy(pinLength = 0, busy = true, message = null) }
        viewModelScope.launch {
            try {
                if (screen == LockScreen.Setup) provision(first) else resetPin(first)
            } finally {
                first.fill('\u0000')
                local.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun provision(pin: CharArray) {
        val manager = container.keyManager
        // Decide on the biometric offer first, so the app is never shown between "PIN created" and "offer".
        val offer = (manager.biometricStatus() as? BiometricStatus.NotEnabled)?.availability == BiometricAvailability.Available
        local.update { it.copy(offerBiometric = offer) }
        when (manager.provision(pin)) {
            ProvisionResult.Success -> Unit
            is ProvisionResult.InvalidPin, ProvisionResult.NotAvailable, ProvisionResult.Failed -> {
                local.update { it.copy(offerBiometric = false, step = PinStep.Enter, message = LockMessage.GenericError) }
            }
        }
    }

    private suspend fun resetPin(pin: CharArray) {
        when (val result = container.keyManager.resetPinAfterBiometricUnlock(pin)) {
            BiometricPinResetResult.Success -> local.update { it.copy(recoveryPending = false, step = PinStep.Enter) }
            is BiometricPinResetResult.InvalidNewPin -> local.update { it.copy(step = PinStep.Enter, message = LockMessage.WeakPin(result.problem)) }
            BiometricPinResetResult.NotAuthorised -> local.update { it.copy(recoveryPending = false, step = PinStep.Enter, message = LockMessage.GenericError) }
            BiometricPinResetResult.Error -> local.update { it.copy(step = PinStep.Enter, message = LockMessage.PinResetFailed) }
        }
    }

    // ------------------------------------------------------------------ unlock

    private fun unlockWithPin() {
        val pin = buffer.copyOf(length)
        wipeBuffer()
        local.update { it.copy(pinLength = 0, busy = true, message = null) }
        viewModelScope.launch {
            try {
                when (val result = container.keyManager.unlockWithPin(pin)) {
                    UnlockResult.Success, UnlockResult.NotProvisioned, is UnlockResult.RecoveryRequired -> Unit // the state flow takes over
                    is UnlockResult.Incorrect -> local.update { it.copy(message = LockMessage.IncorrectPin(result.attemptsBeforeLockout)) }
                    is UnlockResult.LockedOut -> startLockout(result.retryAfterMillis)
                    UnlockResult.Error -> local.update { it.copy(message = LockMessage.GenericError) }
                }
            } finally {
                pin.fill('\u0000')
                local.update { it.copy(busy = false) }
            }
        }
    }

    private fun startLockout(millis: Long) {
        tickJob?.cancel()
        tickJob = viewModelScope.launch {
            var remaining = ceil(millis / 1000.0).toInt().coerceAtLeast(1)
            while (remaining > 0) {
                local.update { it.copy(lockoutSeconds = remaining, message = LockMessage.LockedOut) }
                delay(1_000)
                remaining--
            }
            local.update { it.copy(lockoutSeconds = 0, message = null) }
        }
    }

    fun unlockWithBiometric(authorizer: BiometricAuthorizer) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                when (container.keyManager.unlockWithBiometric(authorizer)) {
                    BiometricUnlockResult.BiometricsChanged -> {
                        local.update { it.copy(biometricEnabled = false, message = LockMessage.BiometricsChanged) }
                    }
                    BiometricUnlockResult.SystemLockout, BiometricUnlockResult.Error -> local.update { it.copy(message = LockMessage.BiometricFailed) }
                    BiometricUnlockResult.Success, BiometricUnlockResult.Cancelled, BiometricUnlockResult.NotEnabled,
                    BiometricUnlockResult.NotLocked, is BiometricUnlockResult.RecoveryRequired,
                    -> Unit
                }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    // ------------------------------------------------------------------ forgotten PIN, recovery, reset

    fun onForgotPin() {
        wipeEntry()
        local.update { it.copy(forgot = true, pinLength = 0, message = null) }
    }

    fun onCancelForgotPin() = local.update { it.copy(forgot = false, message = null) }

    /** Forgotten PIN, biometrics enabled: unlock with a biometric, then the app asks for a new PIN. */
    fun recoverWithBiometric(authorizer: BiometricAuthorizer) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, message = null, recoveryPending = true, forgot = false, step = PinStep.Enter) }
        viewModelScope.launch {
            try {
                when (container.keyManager.unlockWithBiometric(authorizer)) {
                    BiometricUnlockResult.Success -> Unit // recoveryPending stays set: the new-PIN screen is next
                    BiometricUnlockResult.Cancelled -> local.update { it.copy(recoveryPending = false, forgot = true) }
                    BiometricUnlockResult.BiometricsChanged ->
                        local.update { it.copy(recoveryPending = false, forgot = true, biometricEnabled = false, message = LockMessage.BiometricsChanged) }
                    else -> local.update { it.copy(recoveryPending = false, forgot = true, message = LockMessage.BiometricFailed) }
                }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    /** Irreversible. The UI only calls this after an explicit confirmation. */
    fun eraseAndReset() {
        if (local.value.busy) return
        local.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                when (container.keyManager.eraseAndReset()) {
                    ResetResult.Success -> local.update { Local() }
                    ResetResult.Failed -> local.update { it.copy(message = LockMessage.ResetFailed) }
                }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    // ------------------------------------------------------------------ biometric offer after setup

    fun enableBiometric(authorizer: BiometricAuthorizer) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                when (container.keyManager.enableBiometric(authorizer)) {
                    BiometricEnableResult.Success -> local.update { it.copy(offerBiometric = false, biometricEnabled = true) }
                    BiometricEnableResult.Cancelled -> Unit
                    else -> local.update { it.copy(message = LockMessage.BiometricFailed) }
                }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    fun skipBiometricOffer() = local.update { it.copy(offerBiometric = false, message = null) }

    // ------------------------------------------------------------------ helpers

    private suspend fun refreshBiometric() {
        val enabled = container.keyManager.biometricStatus() == BiometricStatus.Enabled
        local.update { it.copy(biometricEnabled = enabled) }
    }

    private fun wipeBuffer() {
        buffer.fill('\u0000')
        length = 0
    }

    /** Wipes everything typed so far, including the first entry of a two-step PIN. */
    private fun wipeEntry() {
        wipeBuffer()
        firstEntry?.fill('\u0000')
        firstEntry = null
    }

    override fun onCleared() {
        buffer.fill('\u0000')
        firstEntry?.fill('\u0000')
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { LockViewModel(container) }
        }
    }
}
